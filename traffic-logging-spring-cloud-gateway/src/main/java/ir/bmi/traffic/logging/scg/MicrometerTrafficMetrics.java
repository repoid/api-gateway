package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.TrafficMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

public class MicrometerTrafficMetrics implements TrafficMetrics {

    private final MeterRegistry registry;

    public MicrometerTrafficMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void eventSubmitted(String destination, boolean accepted) {
        counter("gateway.traffic.events.submitted", destination, "accepted", String.valueOf(accepted))
                .increment();
    }

    @Override
    public void batchWritten(String destination, int size) {
        counter("gateway.traffic.batches.written", destination, null, null).increment(size);
    }

    @Override
    public void eventDropped(String destination, String reason) {
        counter("gateway.traffic.events.dropped", destination, "reason", reason).increment();
    }

    @Override
    public void writeFailed(String destination, int attempt) {
        counter("gateway.traffic.write.failures", destination, null, null).increment();
    }

    private Counter counter(String name, String destination, String extraTagKey, String extraTagValue) {
        io.micrometer.core.instrument.Tags tags = io.micrometer.core.instrument.Tags.of("destination", destination);
        if (extraTagKey != null) {
            tags = tags.and(extraTagKey, extraTagValue);
        }
        return Counter.builder(name).tags(tags).register(registry);
    }
}