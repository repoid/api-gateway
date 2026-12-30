package ir.bmi.traffic.logging;

import java.time.Duration;
import java.util.List;

public interface TrafficEventSink {

    void writeBatch(List<TrafficEvent> batch) throws Exception;

    void flush(Duration timeout);

    void close(Duration timeout);
}