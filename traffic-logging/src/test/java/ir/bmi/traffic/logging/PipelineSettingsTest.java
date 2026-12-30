package ir.bmi.traffic.logging;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PipelineSettingsTest {

    @Test
    void defaultsMatchDesign() {
        PipelineSettings defaults = PipelineSettings.defaults();

        assertThat(defaults.queueCapacity()).isEqualTo(10_000);
        assertThat(defaults.overflowPolicy()).isEqualTo(OverflowPolicy.DROP_NEWEST);
        assertThat(defaults.batchSize()).isEqualTo(200);
        assertThat(defaults.maxDelay()).isEqualTo(Duration.ofMillis(250));
        assertThat(defaults.maxAttempts()).isEqualTo(3);
        assertThat(defaults.initialBackoff()).isEqualTo(Duration.ofMillis(100));
        assertThat(defaults.maxBackoff()).isEqualTo(Duration.ofSeconds(2));
        assertThat(defaults.drainTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void rejectsNonPositiveValues() {
        assertThatThrownBy(() -> valid().queueCapacity(0).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid().batchSize(-1).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid().maxAttempts(0).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid().maxDelay(Duration.ZERO).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid().initialBackoff(Duration.ofMillis(-1)).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid().maxBackoff(null).build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void allowsZeroDrainTimeout() {
        assertThat(valid().drainTimeout(Duration.ZERO).build().drainTimeout()).isEqualTo(Duration.ZERO);
    }

    private static PipelineSettings.Builder valid() {
        return new PipelineSettings.Builder()
                .queueCapacity(100)
                .overflowPolicy(OverflowPolicy.DROP_NEWEST)
                .batchSize(10)
                .maxDelay(Duration.ofMillis(50))
                .maxAttempts(3)
                .initialBackoff(Duration.ofMillis(10))
                .maxBackoff(Duration.ofMillis(100))
                .drainTimeout(Duration.ofSeconds(1));
    }
}