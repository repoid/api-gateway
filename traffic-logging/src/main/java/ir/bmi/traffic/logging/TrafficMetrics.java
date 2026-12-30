package ir.bmi.traffic.logging;

public interface TrafficMetrics {

    TrafficMetrics NOOP = new TrafficMetrics() {
    };

    default void eventSubmitted(String destination, boolean accepted) {
    }

    default void batchWritten(String destination, int size) {
    }

    default void eventDropped(String destination, String reason) {
    }

    default void writeFailed(String destination, int attempt) {
    }
}