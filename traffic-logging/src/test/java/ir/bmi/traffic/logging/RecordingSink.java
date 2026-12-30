package ir.bmi.traffic.logging;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

final class RecordingSink implements TrafficEventSink {

    private final List<TrafficEvent> written = new CopyOnWriteArrayList<>();
    private final AtomicInteger writeCalls = new AtomicInteger();
    private final AtomicInteger flushCalls = new AtomicInteger();
    private final AtomicInteger closeCalls = new AtomicInteger();
    private final AtomicInteger failuresRemaining = new AtomicInteger();
    private final CountDownLatch enteredWrite = new CountDownLatch(1);
    private final CountDownLatch releaseWrite = new CountDownLatch(1);
    private final CountDownLatch blockWrites = new CountDownLatch(1);
    private volatile boolean blockForever;

    void failNextWrites(int count) {
        failuresRemaining.set(count);
    }

    void blockFirstWrite() {
        blockForever = true;
        blockWrites.countDown();
    }

    void releaseFirstWrite() {
        releaseWrite.countDown();
    }

    boolean awaitEnteredWrite() throws InterruptedException {
        return enteredWrite.await(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    List<TrafficEvent> written() {
        return List.copyOf(written);
    }

    int writeCalls() {
        return writeCalls.get();
    }

    int flushCalls() {
        return flushCalls.get();
    }

    int closeCalls() {
        return closeCalls.get();
    }

    @Override
    public void writeBatch(List<TrafficEvent> batch) throws Exception {
        writeCalls.incrementAndGet();
        enteredWrite.countDown();
        if (blockForever) {
            blockWrites.await();
            releaseWrite.await();
        }
        if (failuresRemaining.getAndDecrement() > 0) {
            throw new java.io.IOException("injected write failure");
        }
        written.addAll(batch);
    }

    @Override
    public void flush(Duration timeout) {
        flushCalls.incrementAndGet();
    }

    @Override
    public void close(Duration timeout) {
        closeCalls.incrementAndGet();
    }
}