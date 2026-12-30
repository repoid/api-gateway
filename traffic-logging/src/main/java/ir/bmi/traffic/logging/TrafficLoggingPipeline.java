package ir.bmi.traffic.logging;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

public final class TrafficLoggingPipeline {

    private static final long DROP_WARN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long NANOS_PER_MILLI = 1_000_000L;

    private final List<Worker> workers;
    private final PipelineSettings settings;
    private final TrafficMetrics metrics;
    private final PipelineDiagnostics diagnostics;

    private volatile boolean running;

    public TrafficLoggingPipeline(List<TrafficEventDestination> destinations,
                                  PipelineSettings settings,
                                  TrafficMetrics metrics,
                                  PipelineDiagnostics diagnostics) {
        if (destinations == null || destinations.isEmpty()) {
            throw new IllegalArgumentException("at least one destination is required");
        }
        Set<String> names = new HashSet<>();
        List<String> validatedNames = new ArrayList<>(destinations.size());
        List<TrafficEventSink> validatedSinks = new ArrayList<>(destinations.size());
        for (TrafficEventDestination destination : destinations) {
            if (destination == null) {
                throw new IllegalArgumentException("destination must not be null");
            }
            if (destination.name() == null || destination.name().isBlank()) {
                throw new IllegalArgumentException("destination name must not be blank");
            }
            if (!names.add(destination.name())) {
                throw new IllegalArgumentException("duplicate destination name: " + destination.name());
            }
            TrafficEventSink sink = destination.sink();
            if (sink == null) {
                throw new IllegalArgumentException("destination sink must not be null: " + destination.name());
            }
            validatedNames.add(destination.name());
            validatedSinks.add(sink);
        }
        this.settings = settings == null ? PipelineSettings.defaults() : settings;
        this.metrics = metrics == null ? TrafficMetrics.NOOP : metrics;
        this.diagnostics = diagnostics == null ? PipelineDiagnostics.NOOP : diagnostics;
        List<Worker> newWorkers = new ArrayList<>(validatedNames.size());
        for (int i = 0; i < validatedNames.size(); i++) {
            newWorkers.add(newWorker(validatedNames.get(i), validatedSinks.get(i)));
        }
        this.workers = List.copyOf(newWorkers);
    }

    /**
     * Starts worker threads for every destination and reopens event admission. Idempotent; a no-op
     * while already running.
     */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        for (Worker worker : workers) {
            worker.admissionClosed = false;
            worker.drainDeadline = Long.MAX_VALUE;
            worker.state = DestinationHealth.State.RUNNING;
            worker.thread = new Thread(() -> runWorker(worker), "traffic-logging-" + worker.name);
            worker.thread.setDaemon(true);
            worker.thread.start();
        }
    }

    /**
     * Closes admission, signals all workers to drain within {@code drainTimeout} (falling back to the
     * configured drain timeout when null), and joins each worker within the remaining budget. Returns
     * within roughly the budget even when a worker is stuck: a worker still alive after the budget keeps
     * the {@link DestinationHealth.State#STOPPING} state and its queue is abandoned; it reaches
     * {@link DestinationHealth.State#STOPPED} on its own exit. Never blocks indefinitely on a worker.
     */
    public synchronized void stop(Duration drainTimeout) {
        if (!running) {
            return;
        }
        Duration budget = drainTimeout != null ? drainTimeout : settings.drainTimeout();
        running = false;
        long deadline = System.nanoTime() + budget.toNanos();
        for (Worker worker : workers) {
            worker.drainDeadline = deadline;
            worker.state = DestinationHealth.State.STOPPING;
        }
        for (Worker worker : workers) {
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                break;
            }
            long joinMillis = (remainingNanos + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI;
            try {
                worker.thread.join(joinMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        for (Worker worker : workers) {
            if (worker.thread.isAlive()) {
                diagnostics.warn(worker.name, "worker still alive after drain timeout; abandoning queue");
            } else {
                worker.state = DestinationHealth.State.STOPPED;
            }
        }
    }

    /** Stops the pipeline using the configured drain timeout. */
    public void close() {
        stop(null);
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * Fans one event out to every destination worker. Non-blocking for the drop-based overflow policies;
     * events submitted after admission closes are counted as dropped with reason
     * {@code pipeline-not-running}. Every submitted event is accounted for exactly once as accepted or
     * dropped.
     */
    public void submit(TrafficEvent event) {
        if (event == null) {
            return;
        }
        for (Worker worker : workers) {
            submitTo(worker, event);
        }
    }

    /** Point-in-time health snapshot of every destination worker, in construction order. */
    public List<DestinationHealth> health() {
        return workers.stream().map(this::snapshot).toList();
    }

    private void submitTo(Worker worker, TrafficEvent event) {
        worker.submitted.incrementAndGet();
        boolean accepted;
        worker.admissionLock.lock();
        try {
            if (worker.admissionClosed || !running) {
                accepted = false;
                noteDrop(worker, "pipeline-not-running");
            } else {
                accepted = offer(worker, event);
            }
        } finally {
            worker.admissionLock.unlock();
        }
        if (accepted) {
            worker.accepted.incrementAndGet();
        }
        metrics.eventSubmitted(worker.name, accepted);
    }

    private boolean offer(Worker worker, TrafficEvent event) {
        switch (settings.overflowPolicy()) {
            case DROP_NEWEST -> {
                boolean accepted = worker.queue.offer(event);
                if (!accepted) {
                    noteDrop(worker, "queue-full");
                }
                return accepted;
            }
            case DROP_OLDEST -> {
                if (worker.queue.offer(event)) {
                    return true;
                }
                if (worker.queue.poll() != null) {
                    noteDrop(worker, "queue-full");
                }
                boolean accepted = worker.queue.offer(event);
                if (!accepted) {
                    noteDrop(worker, "queue-full");
                }
                return accepted;
            }
            case BLOCK -> {
                try {
                    worker.queue.put(event);
                    return true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    noteDrop(worker, "interrupted");
                    return false;
                }
            }
            default -> {
                return false;
            }
        }
    }

    private void runWorker(Worker worker) {
        try {
            while (running || !worker.queue.isEmpty()) {
                List<TrafficEvent> batch = nextBatch(worker);
                if (!batch.isEmpty()) {
                    writeBatchWithRetry(worker, batch);
                }
                if (!running && !worker.queue.isEmpty() && System.nanoTime() >= worker.drainDeadline) {
                    dropLeftovers(worker, "drain-timeout");
                }
            }
            sweepAfterLoop(worker);
        } finally {
            worker.state = DestinationHealth.State.STOPPED;
        }
    }

    private void sweepAfterLoop(Worker worker) {
        List<TrafficEvent> leftovers;
        worker.admissionLock.lock();
        try {
            worker.admissionClosed = true;
            leftovers = drainAll(worker);
        } finally {
            worker.admissionLock.unlock();
        }
        if (!leftovers.isEmpty()) {
            if (System.nanoTime() >= worker.drainDeadline) {
                worker.dropped.addAndGet(leftovers.size());
                metrics.eventDropped(worker.name, "drain-timeout");
                diagnostics.warn(worker.name, "dropped " + leftovers.size()
                        + " event(s) admitted during shutdown (drain-timeout)");
            } else {
                writeBatchWithRetry(worker, leftovers);
            }
        }
        closeSink(worker);
    }

    private List<TrafficEvent> drainAll(Worker worker) {
        List<TrafficEvent> drained = new ArrayList<>();
        TrafficEvent event;
        while ((event = worker.queue.poll()) != null) {
            drained.add(event);
        }
        return drained;
    }

    private void closeSink(Worker worker) {
        Duration budget = Duration.ofNanos(Math.max(0, worker.drainDeadline - System.nanoTime()));
        try {
            worker.sink.flush(budget);
        } catch (Exception e) {
            worker.lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            diagnostics.error(worker.name, "failed to flush sink on shutdown", e);
        }
        try {
            worker.sink.close(budget);
        } catch (Exception e) {
            worker.lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            diagnostics.error(worker.name, "failed to close sink on shutdown", e);
        }
    }

    private List<TrafficEvent> nextBatch(Worker worker) {
        try {
            long sliceMillis = Math.max(1, settings.maxDelay().toMillis());
            TrafficEvent first = worker.queue.poll(sliceMillis, TimeUnit.MILLISECONDS);
            if (first == null) {
                return List.of();
            }
            List<TrafficEvent> batch = new ArrayList<>(settings.batchSize());
            batch.add(first);
            while (batch.size() < settings.batchSize()) {
                TrafficEvent next = worker.queue.poll();
                if (next == null) {
                    break;
                }
                batch.add(next);
            }
            return batch;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    private void writeBatchWithRetry(Worker worker, List<TrafficEvent> batch) {
        int attempt = 0;
        long backoffNanos = settings.initialBackoff().toNanos();
        while (true) {
            attempt++;
            try {
                worker.sink.writeBatch(batch);
                worker.batchesWritten.incrementAndGet();
                worker.eventsWritten.addAndGet(batch.size());
                worker.lastError = null;
                metrics.batchWritten(worker.name, batch.size());
                return;
            } catch (Exception e) {
                worker.writeFailures.incrementAndGet();
                worker.lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                metrics.writeFailed(worker.name, attempt);
                if (attempt >= settings.maxAttempts()) {
                    worker.dropped.addAndGet(batch.size());
                    metrics.eventDropped(worker.name, "write-failed");
                    diagnostics.error(worker.name,
                            "failed to write batch of " + batch.size() + " event(s) after " + attempt + " attempt(s)", e);
                    return;
                }
                if (!sleepBackoff(backoffNanos)) {
                    worker.dropped.addAndGet(batch.size());
                    metrics.eventDropped(worker.name, "interrupted");
                    return;
                }
                backoffNanos = Math.min(backoffNanos * 2, settings.maxBackoff().toNanos());
            }
        }
    }

    private boolean sleepBackoff(long nanos) {
        try {
            TimeUnit.NANOSECONDS.sleep(nanos);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void dropLeftovers(Worker worker, String reason) {
        int leftover = worker.queue.size();
        worker.queue.clear();
        if (leftover > 0) {
            worker.dropped.addAndGet(leftover);
            metrics.eventDropped(worker.name, reason);
            diagnostics.warn(worker.name, "dropped " + leftover + " queued event(s) (" + reason + ")");
        }
    }

    private void noteDrop(Worker worker, String reason) {
        worker.dropped.incrementAndGet();
        metrics.eventDropped(worker.name, reason);
        long now = System.nanoTime();
        long last = worker.lastDropWarnNanos.get();
        if (now - last >= DROP_WARN_INTERVAL_NANOS && worker.lastDropWarnNanos.compareAndSet(last, now)) {
            diagnostics.warn(worker.name, "dropping traffic events (" + reason + "); queued="
                    + worker.queue.size() + "/" + settings.queueCapacity());
        }
    }

    private DestinationHealth snapshot(Worker worker) {
        return new DestinationHealth(
                worker.name,
                worker.state,
                worker.queue.size(),
                settings.queueCapacity(),
                worker.submitted.get(),
                worker.accepted.get(),
                worker.dropped.get(),
                worker.writeFailures.get(),
                worker.batchesWritten.get(),
                worker.eventsWritten.get(),
                worker.lastError);
    }

    private Worker newWorker(String name, TrafficEventSink sink) {
        Worker worker = new Worker();
        worker.name = name;
        worker.sink = sink;
        worker.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        return worker;
    }

    private static final class Worker {

        private String name;
        private TrafficEventSink sink;
        private BlockingQueue<TrafficEvent> queue;
        private Thread thread;

        private final ReentrantLock admissionLock = new ReentrantLock();
        private volatile boolean admissionClosed;

        private final AtomicLong submitted = new AtomicLong();
        private final AtomicLong accepted = new AtomicLong();
        private final AtomicLong dropped = new AtomicLong();
        private final AtomicLong writeFailures = new AtomicLong();
        private final AtomicLong batchesWritten = new AtomicLong();
        private final AtomicLong eventsWritten = new AtomicLong();
        private final AtomicLong lastDropWarnNanos = new AtomicLong();

        private volatile DestinationHealth.State state = DestinationHealth.State.STARTING;
        private volatile String lastError;
        private volatile long drainDeadline = Long.MAX_VALUE;
    }
}