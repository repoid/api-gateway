package ir.bmi.traffic.logging;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class TrafficLoggingPipelineTest {

    private static TrafficEvent event(int id) {
        return TrafficEvent.builder()
                .eventId(UUID.nameUUIDFromBytes(("event-" + id).getBytes()))
                .occurredAt(Instant.now())
                .correlationId("corr-" + id)
                .routeId("test-route")
                .method("GET")
                .path("/api/" + id)
                .responseStatus(200)
                .durationNanos(1_000_000)
                .build();
    }

    private static TrafficEventDestination destination(String name, TrafficEventSink sink) {
        return new TrafficEventDestination() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public TrafficEventSink sink() {
                return sink;
            }
        };
    }

    private static PipelineSettings.Builder settings() {
        return new PipelineSettings.Builder()
                .maxDelay(Duration.ofMillis(10))
                .initialBackoff(Duration.ofMillis(1))
                .maxBackoff(Duration.ofMillis(2))
                .drainTimeout(Duration.ofSeconds(5));
    }

    @Test
    void deliversAllEventsInOrder() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(100).batchSize(10).build(),
                null, null);

        pipeline.start();
        for (int i = 0; i < 25; i++) {
            pipeline.submit(event(i));
        }
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).hasSize(25);
        assertThat(sink.written()).extracting(e -> e.correlationId())
                .containsExactlyElementsOf(
                java.util.stream.IntStream.range(0, 25).mapToObj(i -> "corr-" + i).toList());

        DestinationHealth health = pipeline.health().getFirst();
        assertThat(health.state()).isEqualTo(DestinationHealth.State.STOPPED);
        assertThat(health.submitted()).isEqualTo(25);
        assertThat(health.accepted()).isEqualTo(25);
        assertThat(health.dropped()).isZero();
        assertThat(health.eventsWritten()).isEqualTo(25);
        assertThat(health.queued()).isZero();
    }

    @Test
    void dropNewestDiscardsEventsWhenQueueFull() throws Exception {
        RecordingSink sink = new RecordingSink();
        sink.blockFirstWrite();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(2).batchSize(1).overflowPolicy(OverflowPolicy.DROP_NEWEST).build(),
                null, null);

        pipeline.start();
        pipeline.submit(event(0));
        assertThat(sink.awaitEnteredWrite()).isTrue();

        pipeline.submit(event(1));
        pipeline.submit(event(2));
        pipeline.submit(event(3));
        pipeline.submit(event(4));

        assertThat(pipeline.health().getFirst().dropped()).isEqualTo(2);

        sink.releaseFirstWrite();
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).extracting(TrafficEvent::correlationId)
                .containsExactly("corr-0", "corr-1", "corr-2");
    }

    @Test
    void dropOldestEvictsQueuedEventsWhenQueueFull() throws Exception {
        RecordingSink sink = new RecordingSink();
        sink.blockFirstWrite();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(2).batchSize(1).overflowPolicy(OverflowPolicy.DROP_OLDEST).build(),
                null, null);

        pipeline.start();
        pipeline.submit(event(0));
        assertThat(sink.awaitEnteredWrite()).isTrue();

        pipeline.submit(event(1));
        pipeline.submit(event(2));
        pipeline.submit(event(3));

        assertThat(pipeline.health().getFirst().dropped()).isEqualTo(1);

        sink.releaseFirstWrite();
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).extracting(TrafficEvent::correlationId)
                .containsExactlyInAnyOrder("corr-0", "corr-2", "corr-3");
    }

    @Test
    void retriesTransientWriteFailuresUntilSuccess() {
        RecordingSink sink = new RecordingSink();
        sink.failNextWrites(2);
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).batchSize(5).maxAttempts(3).build(),
                null, null);

        pipeline.start();
        pipeline.submit(event(0));
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).hasSize(1);
        assertThat(pipeline.health().getFirst().writeFailures()).isEqualTo(2);
        assertThat(pipeline.health().getFirst().dropped()).isZero();
    }

    @Test
    void dropsBatchAfterExhaustingRetries() {
        RecordingSink sink = new RecordingSink();
        sink.failNextWrites(Integer.MAX_VALUE);
        List<String> errors = new CopyOnWriteArrayList<>();
        PipelineDiagnostics diagnostics = new PipelineDiagnostics() {
            @Override
            public void error(String destination, String message, Throwable cause) {
                errors.add(message);
            }
        };
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).batchSize(3).maxAttempts(2).build(),
                null, diagnostics);

        pipeline.start();
        pipeline.submit(event(0));
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).isEmpty();
        DestinationHealth health = pipeline.health().getFirst();
        assertThat(health.writeFailures()).isEqualTo(2);
        assertThat(health.dropped()).isEqualTo(1);
        assertThat(health.lastError()).contains("injected write failure");
        assertThat(errors).hasSize(1);
    }

    @Test
    void stopDrainsQueuedEventsWithinBudget() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(100).batchSize(1).maxDelay(Duration.ofMillis(1)).build(),
                null, null);

        pipeline.start();
        for (int i = 0; i < 10; i++) {
            pipeline.submit(event(i));
        }
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).hasSize(10);
        assertThat(pipeline.health().getFirst().dropped()).isZero();
    }

    @Test
    void submitAfterStopIsCountedAsDropped() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).build(),
                null, null);

        pipeline.start();
        pipeline.stop(Duration.ofSeconds(1));
        pipeline.submit(event(0));

        DestinationHealth health = pipeline.health().getFirst();
        assertThat(health.submitted()).isEqualTo(1);
        assertThat(health.dropped()).isEqualTo(1);
        assertThat(sink.written()).isEmpty();
    }

    @Test
    void submitBeforeStartIsDropped() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).build(),
                null, null);

        pipeline.submit(event(0));

        assertThat(pipeline.health().getFirst().dropped()).isEqualTo(1);
    }

    @Test
    void fansOutToAllDestinations() {
        RecordingSink first = new RecordingSink();
        RecordingSink second = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("first", first), destination("second", second)),
                settings().queueCapacity(10).build(),
                null, null);

        pipeline.start();
        pipeline.submit(event(0));
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(first.written()).hasSize(1);
        assertThat(second.written()).hasSize(1);
        assertThat(pipeline.health()).hasSize(2);
    }

    @Test
    void rejectsDuplicateDestinationNames() {
        RecordingSink sink = new RecordingSink();
        assertThatThrownBy(() -> new TrafficLoggingPipeline(
                List.of(destination("dup", sink), destination("dup", sink)),
                settings().build(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate destination name");
    }

    @Test
    void rejectsEmptyDestinationList() {
        assertThatThrownBy(() -> new TrafficLoggingPipeline(List.of(), settings().build(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one destination");
    }

    @Test
    void startIsIdempotent() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).build(),
                null, null);

        pipeline.start();
        pipeline.start();
        assertThat(pipeline.isRunning()).isTrue();
        pipeline.stop(Duration.ofSeconds(1));
        assertThat(pipeline.isRunning()).isFalse();
    }

    @Test
    void stopDoesNotBlockIndefinitelyWhenWorkerIsStuck() throws InterruptedException {
        RecordingSink sink = new RecordingSink();
        sink.blockFirstWrite();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).batchSize(1).build(),
                null, null);

        pipeline.start();
        pipeline.submit(event(0));
        assertThat(sink.awaitEnteredWrite()).isTrue();

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> pipeline.stop(Duration.ofMillis(200)));

        DestinationHealth health = pipeline.health().getFirst();
        assertThat(health.state()).isEqualTo(DestinationHealth.State.STOPPING);
        assertThat(health.dropped()).isZero();

        sink.releaseFirstWrite();
        awaitState(pipeline, DestinationHealth.State.STOPPED);

        assertThat(sink.written()).hasSize(1);
        assertThat(sink.flushCalls()).isEqualTo(1);
        assertThat(sink.closeCalls()).isEqualTo(1);
    }

    @Test
    void flushAndCloseAreInvokedExactlyOnceOnShutdown() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).build(),
                null, null);

        pipeline.start();
        pipeline.submit(event(0));
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.flushCalls()).isEqualTo(1);
        assertThat(sink.closeCalls()).isEqualTo(1);
    }

    @Test
    void createsSinkExactlyOncePerDestination() {
        AtomicInteger sinkCalls = new AtomicInteger();
        RecordingSink sink = new RecordingSink();
        TrafficEventDestination counting = new TrafficEventDestination() {
            @Override
            public String name() {
                return "counting";
            }

            @Override
            public TrafficEventSink sink() {
                sinkCalls.incrementAndGet();
                return sink;
            }
        };

        new TrafficLoggingPipeline(List.of(counting), settings().build(), null, null);

        assertThat(sinkCalls.get()).isEqualTo(1);
    }

    @Test
    void restartAfterStopReopensAdmission() {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(10).build(),
                null, null);

        pipeline.start();
        pipeline.stop(Duration.ofSeconds(1));
        pipeline.start();
        pipeline.submit(event(0));
        pipeline.stop(Duration.ofSeconds(5));

        assertThat(sink.written()).hasSize(1);
        DestinationHealth health = pipeline.health().getFirst();
        assertThat(health.state()).isEqualTo(DestinationHealth.State.STOPPED);
        assertThat(health.dropped()).isZero();
    }

    @Test
    void concurrentSubmitDuringShutdownLosesNoEvents() throws Exception {
        RecordingSink sink = new RecordingSink();
        TrafficLoggingPipeline pipeline = new TrafficLoggingPipeline(
                List.of(destination("test", sink)),
                settings().queueCapacity(64).batchSize(8).build(),
                null, null);
        pipeline.start();

        int threads = 8;
        int perThread = 1_000;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                int index = t;
                futures.add(executor.submit(() -> {
                    startGate.await();
                    for (int i = 0; i < perThread; i++) {
                        pipeline.submit(event(index * perThread + i));
                    }
                    return null;
                }));
            }
            startGate.countDown();
            Thread.sleep(20);
            pipeline.stop(Duration.ofSeconds(5));
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
        awaitState(pipeline, DestinationHealth.State.STOPPED);

        DestinationHealth health = pipeline.health().getFirst();
        assertThat(health.submitted()).isEqualTo((long) threads * perThread);
        assertThat(health.accepted() + health.dropped()).isEqualTo(health.submitted());
        assertThat(sink.written()).hasSize((int) health.accepted());
        assertThat(health.state()).isEqualTo(DestinationHealth.State.STOPPED);
    }

    private static void awaitState(TrafficLoggingPipeline pipeline, DestinationHealth.State expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (pipeline.health().getFirst().state() == expected) {
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertThat(pipeline.health().getFirst().state()).isEqualTo(expected);
    }
}