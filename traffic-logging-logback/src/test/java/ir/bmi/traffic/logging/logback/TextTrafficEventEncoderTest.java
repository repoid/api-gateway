package ir.bmi.traffic.logging.logback;

import ir.bmi.traffic.logging.ErrorClass;
import ir.bmi.traffic.logging.IdentityKind;
import ir.bmi.traffic.logging.TrafficEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TextTrafficEventEncoderTest {

    private final TextTrafficEventEncoder encoder = new TextTrafficEventEncoder();

    @Test
    void encodesKeyValues() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .routeId("atm-route")
                .method("POST")
                .path("/api/atm/withdraw")
                .responseStatus(502)
                .durationNanos(2_345_000_000L)
                .upstream("upstream.example:9000")
                .correlationId("corr-42")
                .errorClass(ErrorClass.UPSTREAM_ERROR)
                .identityKind(IdentityKind.MISSING)
                .build();

        String line = encoder.encode(event);

        assertThat(line).startsWith("traffic event=");
        assertThat(line).contains("route=atm-route");
        assertThat(line).contains("method=POST");
        assertThat(line).contains("path=/api/atm/withdraw");
        assertThat(line).contains("status=502");
        assertThat(line).contains("durationMs=2345");
        assertThat(line).contains("upstream=upstream.example:9000");
        assertThat(line).contains("correlationId=corr-42");
        assertThat(line).contains("errorClass=UPSTREAM_ERROR");
        assertThat(line).contains("identityKind=MISSING");
    }

    @Test
    void omitsAbsentOptionalFields() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .build();

        String line = encoder.encode(event);

        assertThat(line).contains("route=-");
        assertThat(line).contains("method=-");
        assertThat(line).contains("path=-");
        assertThat(line).doesNotContain("upstream=");
        assertThat(line).doesNotContain("correlationId=");
        assertThat(line).doesNotContain("errorClass=");
        assertThat(line).doesNotContain("identityValue=");
        assertThat(line).doesNotContain("headers=");
    }

    @Test
    void encodesCapturedHeaders() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .capturedHeaders(Map.of("x-tenant-id", "acme"))
                .build();

        String line = encoder.encode(event);

        assertThat(line).contains("headers={x-tenant-id=acme}");
    }
}