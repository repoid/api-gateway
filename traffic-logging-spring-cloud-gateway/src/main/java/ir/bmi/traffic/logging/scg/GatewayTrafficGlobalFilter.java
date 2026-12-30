package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.CaptureFlags;
import ir.bmi.traffic.logging.CapturePolicy;
import ir.bmi.traffic.logging.ErrorClass;
import ir.bmi.traffic.logging.PolicyResolver;
import ir.bmi.traffic.logging.TrafficEvent;
import ir.bmi.traffic.logging.TrafficLoggingPipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public class GatewayTrafficGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(GatewayTrafficGlobalFilter.class);

    public static final Set<String> DENIED_HEADERS = Set.of(
            "authorization",
            "proxy-authorization",
            "cookie",
            "set-cookie",
            "x-api-key",
            "x-auth-token");

    private static final String UNKNOWN_ROUTE = "unknown";

    private final GatewayTrafficProperties properties;
    private final TrafficLoggingPipeline pipeline;
    private final ClientIdentityProvider identityProvider;
    private final List<TrafficEventEnricher> enrichers;
    private final CapturePolicy basePolicy;

    public GatewayTrafficGlobalFilter(GatewayTrafficProperties properties,
                                      TrafficLoggingPipeline pipeline,
                                      ClientIdentityProvider identityProvider,
                                      List<TrafficEventEnricher> enrichers) {
        this.properties = properties;
        this.pipeline = pipeline;
        this.identityProvider = identityProvider == null ? exchange -> ClientIdentity.MISSING : identityProvider;
        this.enrichers = enrichers == null ? List.of() : List.copyOf(enrichers);
        GatewayTrafficProperties.Policy policy = properties.getPolicy();
        this.basePolicy = new CapturePolicy(
                policy.getHeadersEnabled(),
                policy.getHeaderAllowlist(),
                false,
                null);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long startNanos = System.nanoTime();
        AtomicBoolean emitted = new AtomicBoolean();
        return chain.filter(exchange)
                .doOnSuccess(ignored -> emit(exchange, startNanos, null, false, emitted))
                .doOnError(error -> emit(exchange, startNanos, error, false, emitted))
                .doOnCancel(() -> emit(exchange, startNanos, null, true, emitted));
    }

    private void emit(ServerWebExchange exchange, long startNanos, Throwable error,
                      boolean cancelled, AtomicBoolean emitted) {
        if (!emitted.compareAndSet(false, true)) {
            return;
        }
        try {
            pipeline.submit(buildEvent(exchange, startNanos, error, cancelled));
        } catch (RuntimeException e) {
            log.warn("Traffic logging failed to emit event; request path unaffected", e);
        }
    }

    private TrafficEvent buildEvent(ServerWebExchange exchange, long startNanos, Throwable error,
                                    boolean cancelled) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = route != null ? route.getId() : UNKNOWN_ROUTE;
        CapturePolicy policy = resolvePolicy(routeId);
        ClientIdentity identity = resolveIdentity(exchange);

        TrafficEvent.Builder builder = TrafficEvent.builder()
                .occurredAt(Instant.now())
                .correlationId(CorrelationIds.sanitize(
                        exchange.getRequest().getHeaders().getFirst(properties.getCorrelation().getHeaderName())))
                .routeId(routeId)
                .method(exchange.getRequest().getMethod() != null
                        ? exchange.getRequest().getMethod().name() : null)
                .path(exchange.getRequest().getURI().getPath())
                .responseStatus(responseStatus(exchange))
                .durationNanos(System.nanoTime() - startNanos)
                .upstream(upstream(exchange))
                .errorClass(cancelled ? ErrorClass.CANCELLED : ErrorClassifier.classify(error, responseStatus(exchange)))
                .identityKind(identity.kind())
                .identityValue(identity.value())
                .captureFlags(captureFlags(policy));

        Map<String, String> headers = capturedHeaders(exchange, policy);
        if (!headers.isEmpty()) {
            builder.capturedHeaders(headers);
        }
        for (TrafficEventEnricher enricher : enrichers) {
            try {
                enricher.enrich(builder, exchange);
            } catch (RuntimeException e) {
                log.warn("Traffic event enricher failed; event emitted without its contribution", e);
            }
        }
        return builder.build();
    }

    private ClientIdentity resolveIdentity(ServerWebExchange exchange) {
        try {
            ClientIdentity identity = identityProvider.resolve(exchange);
            return identity != null ? identity : ClientIdentity.MISSING;
        } catch (RuntimeException e) {
            log.warn("Client identity provider failed; event emitted without identity", e);
            return ClientIdentity.MISSING;
        }
    }

    private CapturePolicy resolvePolicy(String routeId) {
        GatewayTrafficProperties.RoutePolicy override = properties.getRoutes().get(routeId);
        if (override == null) {
            return basePolicy;
        }
        return PolicyResolver.resolve(basePolicy,
                new CapturePolicy(override.getHeadersEnabled(), override.getHeaderAllowlist(), false, null));
    }

    private int responseStatus(ServerWebExchange exchange) {
        if (exchange.getResponse().getStatusCode() == null) {
            return 0;
        }
        return exchange.getResponse().getStatusCode().value();
    }

    private String upstream(ServerWebExchange exchange) {
        URI uri = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        if (uri == null || uri.getHost() == null) {
            return null;
        }
        int port = uri.getPort();
        if (port == -1) {
            port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        }
        return uri.getHost() + ":" + port;
    }

    private CaptureFlags captureFlags(CapturePolicy policy) {
        boolean headersCaptured = PolicyResolver.headersEnabled(policy)
                && !PolicyResolver.effectiveAllowlist(policy).isEmpty();
        return new CaptureFlags(headersCaptured, false, false);
    }

    private Map<String, String> capturedHeaders(ServerWebExchange exchange, CapturePolicy policy) {
        List<String> allowlist = PolicyResolver.effectiveAllowlist(policy);
        if (allowlist.isEmpty()) {
            return Map.of();
        }
        HttpHeaders headers = exchange.getRequest().getHeaders();
        Map<String, String> captured = new LinkedHashMap<>();
        for (String name : allowlist) {
            if (DENIED_HEADERS.contains(name)) {
                continue;
            }
            String value = headers.getFirst(name);
            if (value != null) {
                captured.put(name, value);
            }
        }
        return captured;
    }
}