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

public final class TrafficLoggingPipeline {

    private static final long DROP_WARN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);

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
            if (destination.sink() == null) {
                throw new IllegalArgumentException("destination sink must not be null: " + destination.name());
            }
        }
        this.settings = settings == null ? PipelineSettings.defaults() : settings;
        this.metrics = metrics == null ? TrafficMetrics.NOOP : metrics;
        this.diagnostics = diagnostics == null ? PipelineDiagnostics.NOOP : diagnostics;
        this.workers = destinations.stream().map(this::newWorker).toList();
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        for (Worker worker : workers) {
            worker.state = DestinationHealth.State.RUNNING;
            worker.thread = new Thread(() -> runWorker(worker), "traffic-logging-" + worker.name);
            worker.thread.setDaemon(true);
            worker.thread.start();
        }
    }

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
            long remainingMillis = TimeUnit.NANOSECONDS.toMillis(Math.max(0, deadline - System.nanoTime()));
            try {
                worker.thread.join(remainingMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (Worker worker : workers) {
            if (worker.thread.isAlive()) {
                diagnostics.warn(worker.name, "worker still alive after drain timeout; abandoning queue");
            }
            dropLeftovers(worker, "drain-timeout");
            worker.state = DestinationHealth.State.STOPPED;
        }
    }

    public void close() {
        stop(null);
    }

    public boolean isRunning() {
        return running;
    }

    public void submit(TrafficEvent event) {
        if (event == null) {
            return;
        }
        for (Worker worker : workers) {
            submitTo(worker, event);
        }
    }

    public List<DestinationHealth> health() {
        return workers.stream().map(this::snapshot).toList();
    }

    private void submitTo(Worker worker, TrafficEvent event) {
        worker.submitted.incrementAndGet();
        if (!running) {
            noteDrop(worker, "pipeline-not-running");
            metrics.eventSubmitted(worker.name, false);
            return;
        }
        boolean accepted;
        switch (settings.overflowPolicy()) {
            case DROP_NEWEST -> accepted = worker.queue.offer(event);
            case DROP_OLDEST -> {
                if (worker.queue.offer(event)) {
                    accepted = true;
                } else {
                    if (worker.queue.poll() != null) {
                        noteDrop(worker, "queue-full");
                    }
                    accepted = worker.queue.offer(event);
                }
            }
            case BLOCK -> {
                try {
                    worker.queue.put(event);
                    accepted = true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    accepted = false;
                }
            }
            default -> accepted = false;
        }
        if (accepted) {
            worker.accepted.incrementAndGet();
        } else {
            noteDrop(worker, "queue-full");
        }
        metrics.eventSubmitted(worker.name, accepted);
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
        } finally {
            worker.state = DestinationHealth.State.STOPPED;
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

    private Worker newWorker(TrafficEventDestination destination) {
        Worker worker = new Worker();
        worker.name = destination.name();
        worker.sink = destination.sink();
        worker.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        return worker;
    }

    private static final class Worker {

        private String name;
        private TrafficEventSink sink;
        private BlockingQueue<TrafficEvent> queue;
        private Thread thread;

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