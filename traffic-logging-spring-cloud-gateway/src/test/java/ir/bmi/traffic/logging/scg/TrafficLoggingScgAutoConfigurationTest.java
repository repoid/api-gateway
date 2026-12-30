package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.OverflowPolicy;
import ir.bmi.traffic.logging.TrafficEvent;
import ir.bmi.traffic.logging.TrafficEventDestination;
import ir.bmi.traffic.logging.TrafficEventSink;
import ir.bmi.traffic.logging.TrafficLoggingPipeline;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TrafficLoggingScgAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficLoggingScgAutoConfiguration.class));

    @Test
    void doesNotActivateByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(TrafficLoggingPipeline.class));
    }

    @Test
    void activatesWhenEnabled() {
        runner.withPropertyValues("gateway-logging.traffic.enabled=true")
                .withBean(TrafficEventDestination.class, RecordingDestination::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(TrafficLoggingPipeline.class);
                    assertThat(context).hasSingleBean(GatewayTrafficGlobalFilter.class);
                    assertThat(context).hasSingleBean(TrafficPipelineLifecycle.class);
                    assertThat(context).hasSingleBean(ClientIdentityProvider.class);
                    TrafficPipelineLifecycle lifecycle = context.getBean(TrafficPipelineLifecycle.class);
                    assertThat(lifecycle.isRunning()).isTrue();
                    assertThat(lifecycle.getPhase()).isEqualTo(TrafficPipelineLifecycle.PHASE);
                    assertThat(lifecycle.getPhase()).isLessThan(Integer.MAX_VALUE - 1024);
                });
    }

    @Test
    void failsWhenNoDestinationExists() {
        runner.withPropertyValues("gateway-logging.traffic.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("TrafficEventDestination");
                });
    }

    @Test
    void failsOnBlockOverflowPolicy() {
        runner.withPropertyValues("gateway-logging.traffic.enabled=true",
                        "gateway-logging.traffic.queue.overflow-policy=BLOCK")
                .withBean(TrafficEventDestination.class, RecordingDestination::new)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("BLOCK");
                });
    }

    @Test
    void bindsQueueAndBatchSettings() {
        runner.withPropertyValues("gateway-logging.traffic.enabled=true",
                        "gateway-logging.traffic.queue.capacity=50",
                        "gateway-logging.traffic.batch.size=5")
                .withBean(TrafficEventDestination.class, RecordingDestination::new)
                .run(context -> {
                    GatewayTrafficProperties properties = context.getBean(GatewayTrafficProperties.class);
                    assertThat(properties.getQueue().getCapacity()).isEqualTo(50);
                    assertThat(properties.getBatch().getSize()).isEqualTo(5);
                    assertThat(properties.getQueue().getOverflowPolicy()).isEqualTo(OverflowPolicy.DROP_NEWEST);
                });
    }

    private static final class RecordingDestination implements TrafficEventDestination {

        @Override
        public String name() {
            return "recording";
        }

        @Override
        public TrafficEventSink sink() {
            return new TrafficEventSink() {
                @Override
                public void writeBatch(List<TrafficEvent> batch) {
                }

                @Override
                public void flush(Duration timeout) {
                }

                @Override
                public void close(Duration timeout) {
                }
            };
        }
    }
}