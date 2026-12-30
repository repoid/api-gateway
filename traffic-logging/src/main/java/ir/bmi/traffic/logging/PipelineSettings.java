package ir.bmi.traffic.logging;

import java.time.Duration;
import java.util.Objects;

public record PipelineSettings(
        int queueCapacity,
        OverflowPolicy overflowPolicy,
        int batchSize,
        Duration maxDelay,
        int maxAttempts,
        Duration initialBackoff,
        Duration maxBackoff,
        Duration drainTimeout) {

    public PipelineSettings {
        Objects.requireNonNull(overflowPolicy, "overflowPolicy");
        if (queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be positive");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        requirePositive(maxDelay, "maxDelay");
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
        requirePositive(initialBackoff, "initialBackoff");
        requirePositive(maxBackoff, "maxBackoff");
        if (drainTimeout == null || drainTimeout.isNegative()) {
            throw new IllegalArgumentException("drainTimeout must not be negative");
        }
    }

    public static PipelineSettings defaults() {
        return new PipelineSettings(
                10_000,
                OverflowPolicy.DROP_NEWEST,
                200,
                Duration.ofMillis(250),
                3,
                Duration.ofMillis(100),
                Duration.ofSeconds(2),
                Duration.ofSeconds(10));
    }

    public static final class Builder {
        private PipelineSettings value = defaults();

        public Builder queueCapacity(int queueCapacity) {
            value = new PipelineSettings(queueCapacity, value.overflowPolicy, value.batchSize,
                    value.maxDelay, value.maxAttempts, value.initialBackoff, value.maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder overflowPolicy(OverflowPolicy overflowPolicy) {
            value = new PipelineSettings(value.queueCapacity, overflowPolicy, value.batchSize,
                    value.maxDelay, value.maxAttempts, value.initialBackoff, value.maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder batchSize(int batchSize) {
            value = new PipelineSettings(value.queueCapacity, value.overflowPolicy, batchSize,
                    value.maxDelay, value.maxAttempts, value.initialBackoff, value.maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder maxDelay(Duration maxDelay) {
            value = new PipelineSettings(value.queueCapacity, value.overflowPolicy, value.batchSize,
                    maxDelay, value.maxAttempts, value.initialBackoff, value.maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder maxAttempts(int maxAttempts) {
            value = new PipelineSettings(value.queueCapacity, value.overflowPolicy, value.batchSize,
                    value.maxDelay, maxAttempts, value.initialBackoff, value.maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder initialBackoff(Duration initialBackoff) {
            value = new PipelineSettings(value.queueCapacity, value.overflowPolicy, value.batchSize,
                    value.maxDelay, value.maxAttempts, initialBackoff, value.maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder maxBackoff(Duration maxBackoff) {
            value = new PipelineSettings(value.queueCapacity, value.overflowPolicy, value.batchSize,
                    value.maxDelay, value.maxAttempts, value.initialBackoff, maxBackoff,
                    value.drainTimeout);
            return this;
        }

        public Builder drainTimeout(Duration drainTimeout) {
            value = new PipelineSettings(value.queueCapacity, value.overflowPolicy, value.batchSize,
                    value.maxDelay, value.maxAttempts, value.initialBackoff, value.maxBackoff,
                    drainTimeout);
            return this;
        }

        public PipelineSettings build() {
            return value;
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}