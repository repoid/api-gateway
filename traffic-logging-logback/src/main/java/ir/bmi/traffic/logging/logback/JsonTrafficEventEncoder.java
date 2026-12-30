package ir.bmi.traffic.logging.logback;

import ir.bmi.traffic.logging.TrafficEvent;

import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;

public final class JsonTrafficEventEncoder implements TrafficEventEncoder {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX").withZone(java.time.ZoneOffset.UTC);

    @Override
    public String encode(TrafficEvent event) {
        Objects.requireNonNull(event, "event");
        StringBuilder json = new StringBuilder(256);
        json.append("{\"schemaVersion\":").append(event.schemaVersion()).append(',');
        field(json, "eventId", event.eventId().toString());
        json.append(',');
        field(json, "occurredAt", TIMESTAMP.format(event.occurredAt()));
        if (event.persistedAt() != null) {
            json.append(',');
            field(json, "persistedAt", TIMESTAMP.format(event.persistedAt()));
        }
        optional(json, "correlationId", event.correlationId());
        optional(json, "traceId", event.traceId());
        optional(json, "spanId", event.spanId());
        optional(json, "routeId", event.routeId());
        optional(json, "method", event.method());
        optional(json, "path", event.path());
        json.append(',');
        json.append("\"responseStatus\":").append(event.responseStatus());
        json.append(',');
        json.append("\"durationNanos\":").append(event.durationNanos());
        optional(json, "upstream", event.upstream());
        json.append(',');
        field(json, "errorClass", event.errorClass().name());
        json.append(',');
        field(json, "identityKind", event.identityKind().name());
        optional(json, "identityValue", event.identityValue());
        json.append(',');
        json.append("\"headers\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : event.capturedHeaders().entrySet()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            field(json, entry.getKey(), entry.getValue());
        }
        json.append('}');
        json.append(',');
        json.append("\"headersCaptured\":").append(event.captureFlags().headersCaptured());
        json.append(',');
        json.append("\"bodyCaptured\":").append(event.captureFlags().bodyCaptured());
        json.append(',');
        json.append("\"redacted\":").append(event.captureFlags().redacted());
        json.append('}');
        return json.toString();
    }

    private static void field(StringBuilder json, String name, String value) {
        json.append('"').append(escape(name)).append("\":\"").append(escape(value)).append('"');
    }

    private static void optional(StringBuilder json, String name, String value) {
        if (value != null && !value.isEmpty()) {
            json.append(',');
            field(json, name, value);
        }
    }

    static String escape(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }
}