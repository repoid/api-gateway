package ir.bmi.traffic.logging;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrafficEventTest {

    @Test
    void builderAppliesDefaults() {
        TrafficEvent event = TrafficEvent.builder().occurredAt(Instant.now()).build();

        assertThat(event.schemaVersion()).isEqualTo(TrafficEvent.CURRENT_SCHEMA_VERSION);
        assertThat(event.eventId()).isNotNull();
        assertThat(event.errorClass()).isEqualTo(ErrorClass.NONE);
        assertThat(event.identityKind()).isEqualTo(IdentityKind.MISSING);
        assertThat(event.capturedHeaders()).isEmpty();
        assertThat(event.captureFlags()).isEqualTo(CaptureFlags.NONE);
    }

    @Test
    void eventIdsAreDistinct() {
        Instant now = Instant.now();
        assertThat(TrafficEvent.builder().occurredAt(now).build().eventId())
                .isNotEqualTo(TrafficEvent.builder().occurredAt(now).build().eventId());
    }

    @Test
    void requiresOccurredAt() {
        assertThatThrownBy(() -> TrafficEvent.builder().build())
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("occurredAt");
    }

    @Test
    void requiresEventId() {
        assertThatThrownBy(() -> TrafficEvent.builder().occurredAt(Instant.now()).eventId(null).build())
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("eventId");
    }

    @Test
    void rejectsNonPositiveSchemaVersion() {
        assertThatThrownBy(() -> TrafficEvent.builder()
                .occurredAt(Instant.now())
                .schemaVersion(0)
                .build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schemaVersion");
    }

    @Test
    void capturedHeadersAreDefensivelyCopied() {
        Map<String, String> headers = new HashMap<>();
        headers.put("x-request-id", "abc");
        TrafficEvent event = TrafficEvent.builder().occurredAt(Instant.now()).capturedHeaders(headers).build();

        headers.put("x-extra", "def");

        assertThat(event.capturedHeaders()).containsOnlyKeys("x-request-id");
        assertThatThrownBy(() -> event.capturedHeaders().put("x-new", "1"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}