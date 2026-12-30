package ir.bmi.traffic.logging;

import java.time.Duration;
import java.util.List;

/**
 * Append-only destination of {@link TrafficEvent} batches owned by a {@link TrafficLoggingPipeline}.
 *
 * <p>Lifecycle and threading contract:
 * <ul>
 *   <li>{@link #writeBatch(List)} is invoked exclusively on the pipeline's worker thread for the owning
 *       destination. Throwing triggers the pipeline's retry policy; a batch whose retries are exhausted
 *       is counted as dropped.</li>
 *   <li>{@link #flush(Duration)} is invoked exactly once, on the worker thread, after the queue has been
 *       drained or abandoned at the drain deadline and before {@link #close}. A non-positive timeout
 *       means best effort without waiting.</li>
 *   <li>{@link #close(Duration)} is invoked exactly once, on the worker thread, after {@link #flush},
 *       when the worker terminates permanently. Timeout semantics match {@link #flush}.</li>
 * </ul>
 *
 * <p>Implementations are only guaranteed single-thread access from the owning worker; any additional
 * external reachability must be made thread-safe by the implementation.
 */
public interface TrafficEventSink {

    void writeBatch(List<TrafficEvent> batch) throws Exception;

    void flush(Duration timeout);

    void close(Duration timeout);
}