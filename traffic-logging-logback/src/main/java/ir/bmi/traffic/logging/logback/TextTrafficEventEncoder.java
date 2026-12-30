package ir.bmi.traffic.logging.logback;

import ir.bmi.traffic.logging.TrafficEvent;

import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;

public final class TextTrafficEventEncoder implements TrafficEventEncoder {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX").withZone(java.time.ZoneOffset.UTC);

    @Override
    public String encode(TrafficEvent event) {
        Objects.requireNonNull(event, "event");
        StringBuilder line = new StringBuilder(256);
        line.append("traffic event=")
                .append(event.eventId())
                .append(" occurredAt=").append(TIMESTAMP.format(event.occurredAt()))
                .append(" route=").append(orDash(event.routeId()))
                .append(" method=").append(orDash(event.method()))
                .append(" path=").append(orDash(event.path()))
                .append(" status=").append(event.responseStatus())
                .append(" durationMs=").append(event.durationNanos() / 1_000_000L);
        if (event.upstream() != null && !event.upstream().isEmpty()) {
            line.append(" upstream=").append(event.upstream());
        }
        if (event.correlationId() != null && !event.correlationId().isEmpty()) {
            line.append(" correlationId=").append(event.correlationId());
        }
        if (event.errorClass() != ir.bmi.traffic.logging.ErrorClass.NONE) {
            line.append(" errorClass=").append(event.errorClass());
        }
        line.append(" identityKind=").append(event.identityKind());
        if (event.identityValue() != null && !event.identityValue().isEmpty()) {
            line.append(" identityValue=").append(event.identityValue());
        }
        if (!event.capturedHeaders().isEmpty()) {
            line.append(" headers={");
            boolean first = true;
            for (Map.Entry<String, String> entry : event.capturedHeaders().entrySet()) {
                if (!first) {
                    line.append(',');
                }
                first = false;
                line.append(entry.getKey()).append('=').append(entry.getValue());
            }
            line.append('}');
        }
        return line.toString();
    }

    private static String orDash(String value) {
        return value == null || value.isEmpty() ? "-" : value;
    }
}