package ir.bmi.traffic.logging;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record TrafficEvent(
        int schemaVersion,
        UUID eventId,
        Instant occurredAt,
        Instant persistedAt,
        String correlationId,
        String traceId,
        String spanId,
        String routeId,
        String method,
        String path,
        int responseStatus,
        long durationNanos,
        String upstream,
        ErrorClass errorClass,
        IdentityKind identityKind,
        String identityValue,
        Map<String, String> capturedHeaders,
        CaptureFlags captureFlags) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public TrafficEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        errorClass = errorClass == null ? ErrorClass.NONE : errorClass;
        identityKind = identityKind == null ? IdentityKind.MISSING : identityKind;
        capturedHeaders = capturedHeaders == null ? Map.of() : Map.copyOf(capturedHeaders);
        captureFlags = captureFlags == null ? CaptureFlags.NONE : captureFlags;
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private int schemaVersion = CURRENT_SCHEMA_VERSION;
        private UUID eventId = UUID.randomUUID();
        private Instant occurredAt;
        private Instant persistedAt;
        private String correlationId;
        private String traceId;
        private String spanId;
        private String routeId;
        private String method;
        private String path;
        private int responseStatus;
        private long durationNanos;
        private String upstream;
        private ErrorClass errorClass;
        private IdentityKind identityKind;
        private String identityValue;
        private Map<String, String> capturedHeaders = Map.of();
        private CaptureFlags captureFlags;

        private Builder() {
        }

        public Builder schemaVersion(int schemaVersion) {
            this.schemaVersion = schemaVersion;
            return this;
        }

        public Builder eventId(UUID eventId) {
            this.eventId = eventId;
            return this;
        }

        public Builder occurredAt(Instant occurredAt) {
            this.occurredAt = occurredAt;
            return this;
        }

        public Builder persistedAt(Instant persistedAt) {
            this.persistedAt = persistedAt;
            return this;
        }

        public Builder correlationId(String correlationId) {
            this.correlationId = correlationId;
            return this;
        }

        public Builder traceId(String traceId) {
            this.traceId = traceId;
            return this;
        }

        public Builder spanId(String spanId) {
            this.spanId = spanId;
            return this;
        }

        public Builder routeId(String routeId) {
            this.routeId = routeId;
            return this;
        }

        public Builder method(String method) {
            this.method = method;
            return this;
        }

        public Builder path(String path) {
            this.path = path;
            return this;
        }

        public Builder responseStatus(int responseStatus) {
            this.responseStatus = responseStatus;
            return this;
        }

        public Builder durationNanos(long durationNanos) {
            this.durationNanos = durationNanos;
            return this;
        }

        public Builder upstream(String upstream) {
            this.upstream = upstream;
            return this;
        }

        public Builder errorClass(ErrorClass errorClass) {
            this.errorClass = errorClass;
            return this;
        }

        public Builder identityKind(IdentityKind identityKind) {
            this.identityKind = identityKind;
            return this;
        }

        public Builder identityValue(String identityValue) {
            this.identityValue = identityValue;
            return this;
        }

        public Builder capturedHeaders(Map<String, String> capturedHeaders) {
            this.capturedHeaders = capturedHeaders;
            return this;
        }

        public Builder captureFlags(CaptureFlags captureFlags) {
            this.captureFlags = captureFlags;
            return this;
        }

        public TrafficEvent build() {
            return new TrafficEvent(schemaVersion, eventId, occurredAt, persistedAt, correlationId, traceId,
                    spanId, routeId, method, path, responseStatus, durationNanos, upstream, errorClass,
                    identityKind, identityValue, capturedHeaders, captureFlags);
        }
    }
}