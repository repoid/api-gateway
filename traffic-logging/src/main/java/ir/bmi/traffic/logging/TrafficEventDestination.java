package ir.bmi.traffic.logging;

/**
 * Named endpoint that contributes a {@link TrafficEventSink} to a {@link TrafficLoggingPipeline}.
 *
 * <p>{@link #sink()} is invoked exactly once, during pipeline construction, and the returned instance is
 * retained for the lifetime of the pipeline. Implementations must return a stable, reusable sink and
 * must not rely on per-call construction; returning a fresh sink on every call would leave the retained
 * instance unvalidated and unused.
 */
public interface TrafficEventDestination {

    String name();

    TrafficEventSink sink();
}