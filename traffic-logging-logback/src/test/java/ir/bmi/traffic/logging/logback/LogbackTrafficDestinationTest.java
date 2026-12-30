package ir.bmi.traffic.logging.logback;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ir.bmi.traffic.logging.TrafficEvent;
import ir.bmi.traffic.logging.TrafficEventSink;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogbackTrafficDestinationTest {

    private Logger trafficLogger;
    private ListAppender<ILoggingEvent> appender;
    private LogbackTrafficDestination destination;

    @BeforeEach
    void setUp() {
        trafficLogger = (Logger) LoggerFactory.getLogger("GATEWAY_TRAFFIC");
        appender = new ListAppender<>();
        appender.start();
        trafficLogger.addAppender(appender);
        trafficLogger.setLevel(Level.INFO);
        destination = new LogbackTrafficDestination(new TextTrafficEventEncoder(), "GATEWAY_TRAFFIC");
    }

    @AfterEach
    void tearDown() {
        trafficLogger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void hasStableName() {
        assertThat(destination.name()).isEqualTo("logback");
    }

    @Test
    void writesOneLogEventPerTrafficEventWithMarker() throws Exception {
        TrafficEventSink sink = destination.sink();
        sink.writeBatch(List.of(
                TrafficEvent.builder().occurredAt(Instant.parse("2026-12-30T10:00:00Z")).build(),
                TrafficEvent.builder().occurredAt(Instant.parse("2026-12-30T10:00:01Z")).build()));

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list).allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getMarkerList()).contains(LogbackTrafficDestination.MARKER);
            assertThat(event.getFormattedMessage()).startsWith("traffic event=");
        });
    }

    @Test
    void flushAndCloseAreNoOps() {
        TrafficEventSink sink = destination.sink();
        sink.flush(Duration.ofSeconds(1));
        sink.close(Duration.ofSeconds(1));
        assertThat(appender.list).isEmpty();
    }
}