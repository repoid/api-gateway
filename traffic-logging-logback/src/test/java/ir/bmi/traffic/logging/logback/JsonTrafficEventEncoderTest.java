package ir.bmi.traffic.logging.logback;

import ir.bmi.traffic.logging.CaptureFlags;
import ir.bmi.traffic.logging.ErrorClass;
import ir.bmi.traffic.logging.IdentityKind;
import ir.bmi.traffic.logging.TrafficEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class JsonTrafficEventEncoderTest {

    private final JsonTrafficEventEncoder encoder = new JsonTrafficEventEncoder();

    @Test
    void encodesRequiredFields() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .routeId("atm-route")
                .method("GET")
                .path("/api/atm/inquiries")
                .responseStatus(200)
                .durationNanos(1_500_000L)
                .build();

        String json = encoder.encode(event);

        assertThat(json).startsWith("{").endsWith("}");
        assertThat(json).contains("\"schemaVersion\":1");
        assertThat(json).contains("\"eventId\":\"" + event.eventId() + "\"");
        assertThat(json).contains("\"routeId\":\"atm-route\"");
        assertThat(json).contains("\"method\":\"GET\"");
        assertThat(json).contains("\"path\":\"/api/atm/inquiries\"");
        assertThat(json).contains("\"responseStatus\":200");
        assertThat(json).contains("\"durationNanos\":1500000");
        assertThat(json).contains("\"errorClass\":\"NONE\"");
        assertThat(json).contains("\"identityKind\":\"MISSING\"");
        assertThat(json).contains("\"headersCaptured\":false");
        assertThat(json).contains("\"bodyCaptured\":false");
        assertThat(json).contains("\"redacted\":false");
    }

    @Test
    void omitsAbsentOptionalFields() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .build();

        String json = encoder.encode(event);

        assertThat(json).doesNotContain("correlationId");
        assertThat(json).doesNotContain("traceId");
        assertThat(json).doesNotContain("routeId");
        assertThat(json).doesNotContain("upstream");
        assertThat(json).doesNotContain("identityValue");
        assertThat(json).contains("\"headers\":{}");
    }

    @Test
    void escapesSpecialCharacters() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .correlationId("he said \"hi\"\nnext\tline\\end")
                .build();

        String json = encoder.encode(event);

        assertThat(json).contains("he said \\\"hi\\\"\\nnext\\tline\\\\end");
        assertThat(json).doesNotContain("he said \"hi\"\n");
    }

    @Test
    void encodesCapturedHeaders() {
        TrafficEvent event = TrafficEvent.builder()
                .occurredAt(Instant.parse("2026-12-30T10:00:00Z"))
                .capturedHeaders(Map.of("x-tenant-id", "acme"))
                .captureFlags(new CaptureFlags(true, false, false))
                .errorClass(ErrorClass.UPSTREAM_ERROR)
                .identityKind(IdentityKind.ASSERTED_UNVERIFIED)
                .identityValue("terminal-42")
                .build();

        String json = encoder.encode(event);

        assertThat(json).contains("\"headers\":{\"x-tenant-id\":\"acme\"}");
        assertThat(json).contains("\"errorClass\":\"UPSTREAM_ERROR\"");
        assertThat(json).contains("\"identityKind\":\"ASSERTED_UNVERIFIED\"");
        assertThat(json).contains("\"identityValue\":\"terminal-42\"");
        assertThat(json).contains("\"headersCaptured\":true");
    }
}