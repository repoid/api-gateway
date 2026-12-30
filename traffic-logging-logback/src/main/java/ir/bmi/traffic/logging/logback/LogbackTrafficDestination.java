package ir.bmi.traffic.logging.logback;

import ir.bmi.traffic.logging.TrafficEvent;
import ir.bmi.traffic.logging.TrafficEventDestination;
import ir.bmi.traffic.logging.TrafficEventSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

public final class LogbackTrafficDestination implements TrafficEventDestination {

    public static final String NAME = "logback";

    public static final Marker MARKER = MarkerFactory.getMarker("TRAFFIC_EVENT");

    private final Logger logger;
    private final TrafficEventEncoder encoder;

    public LogbackTrafficDestination(TrafficEventEncoder encoder, String loggerName) {
        this.encoder = Objects.requireNonNull(encoder, "encoder");
        this.logger = LoggerFactory.getLogger(
                loggerName == null || loggerName.isBlank() ? "GATEWAY_TRAFFIC" : loggerName);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public TrafficEventSink sink() {
        return new LogbackSink();
    }

    private final class LogbackSink implements TrafficEventSink {

        @Override
        public void writeBatch(List<TrafficEvent> batch) {
            for (TrafficEvent event : batch) {
                logger.info(MARKER, encoder.encode(event));
            }
        }

        @Override
        public void flush(Duration timeout) {
        }

        @Override
        public void close(Duration timeout) {
        }
    }
}