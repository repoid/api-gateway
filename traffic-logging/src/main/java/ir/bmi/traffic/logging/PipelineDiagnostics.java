package ir.bmi.traffic.logging;

public interface PipelineDiagnostics {

    PipelineDiagnostics NOOP = new PipelineDiagnostics() {
    };

    default void warn(String destination, String message) {
    }

    default void error(String destination, String message, Throwable cause) {
    }
}