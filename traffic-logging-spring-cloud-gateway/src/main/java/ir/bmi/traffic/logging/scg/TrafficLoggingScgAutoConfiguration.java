package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.IdentityKind;
import ir.bmi.traffic.logging.PipelineDiagnostics;
import ir.bmi.traffic.logging.PipelineSettings;
import ir.bmi.traffic.logging.TrafficEventDestination;
import ir.bmi.traffic.logging.TrafficLoggingPipeline;
import ir.bmi.traffic.logging.TrafficMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.server.ServerWebExchange;

import java.util.List;

@AutoConfiguration
@ConditionalOnClass({GlobalFilter.class, TrafficLoggingPipeline.class})
@EnableConfigurationProperties(GatewayTrafficProperties.class)
@ConditionalOnProperty(prefix = "gateway-logging.traffic", name = "enabled", havingValue = "true")
public class TrafficLoggingScgAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TrafficLoggingPipeline trafficLoggingPipeline(GatewayTrafficProperties properties,
                                                         ObjectProvider<TrafficEventDestination> destinations,
                                                         ObjectProvider<TrafficMetrics> metrics,
                                                         ObjectProvider<PipelineDiagnostics> diagnostics) {
        properties.validate();
        List<TrafficEventDestination> resolved = destinations.orderedStream().toList();
        if (resolved.isEmpty()) {
            throw new IllegalStateException(
                    "gateway-logging.traffic.enabled=true requires at least one TrafficEventDestination bean");
        }
        TrafficMetrics trafficMetrics = metrics.getIfAvailable(() -> TrafficMetrics.NOOP);
        PipelineDiagnostics pipelineDiagnostics =
                diagnostics.getIfAvailable(() -> PipelineDiagnostics.NOOP);
        return new TrafficLoggingPipeline(resolved, toSettings(properties), trafficMetrics, pipelineDiagnostics);
    }

    @Bean
    @ConditionalOnMissingBean
    public GatewayTrafficGlobalFilter gatewayTrafficGlobalFilter(GatewayTrafficProperties properties,
                                                                 TrafficLoggingPipeline pipeline,
                                                                 ObjectProvider<ClientIdentityProvider> identityProvider,
                                                                 ObjectProvider<TrafficEventEnricher> enrichers) {
        return new GatewayTrafficGlobalFilter(properties, pipeline,
                identityProvider.getIfAvailable(), enrichers.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean
    public TrafficPipelineLifecycle trafficPipelineLifecycle(TrafficLoggingPipeline pipeline,
                                                             GatewayTrafficProperties properties) {
        return new TrafficPipelineLifecycle(pipeline, properties.getShutdown().getDrainTimeout());
    }

    @Bean
    @ConditionalOnMissingBean(ClientIdentityProvider.class)
    public ClientIdentityProvider headerClientIdentityProvider() {
        return new HeaderClientIdentityProvider();
    }

    @Bean
    @ConditionalOnMissingBean
    public Slf4jPipelineDiagnostics slf4jPipelineDiagnostics() {
        return new Slf4jPipelineDiagnostics();
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class MicrometerConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean(TrafficMetrics.class)
        public MicrometerTrafficMetrics micrometerTrafficMetrics(MeterRegistry registry) {
            return new MicrometerTrafficMetrics(registry);
        }
    }

    private static PipelineSettings toSettings(GatewayTrafficProperties properties) {
        return new PipelineSettings(
                properties.getQueue().getCapacity(),
                properties.getQueue().getOverflowPolicy(),
                properties.getBatch().getSize(),
                properties.getBatch().getMaxDelay(),
                properties.getRetry().getMaxAttempts(),
                properties.getRetry().getInitialBackoff(),
                properties.getRetry().getMaxBackoff(),
                properties.getShutdown().getDrainTimeout());
    }

    static class HeaderClientIdentityProvider implements ClientIdentityProvider {

        static final String HEADER = "X-Client-Id";

        @Override
        public ClientIdentity resolve(ServerWebExchange exchange) {
            String value = exchange.getRequest().getHeaders().getFirst(HEADER);
            if (value == null || value.isBlank()) {
                return ClientIdentity.MISSING;
            }
            return new ClientIdentity(IdentityKind.ASSERTED_UNVERIFIED, value);
        }
    }
}