package ir.bmi.traffic.logging;

public record DestinationHealth(
        String name,
        State state,
        int queued,
        int capacity,
        long submitted,
        long accepted,
        long dropped,
        long writeFailures,
        long batchesWritten,
        long eventsWritten,
        String lastError) {

    public enum State {
        STARTING,
        RUNNING,
        STOPPING,
        STOPPED
    }
}