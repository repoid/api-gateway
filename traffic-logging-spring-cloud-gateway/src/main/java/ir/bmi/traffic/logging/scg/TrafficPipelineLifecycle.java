package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.TrafficLoggingPipeline;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;

public class TrafficPipelineLifecycle implements SmartLifecycle {

    public static final int PHASE = Integer.MAX_VALUE - 2048;

    private final TrafficLoggingPipeline pipeline;
    private final Duration drainTimeout;
    private volatile boolean running;

    public TrafficPipelineLifecycle(TrafficLoggingPipeline pipeline, Duration drainTimeout) {
        this.pipeline = pipeline;
        this.drainTimeout = drainTimeout;
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        pipeline.start();
        running = true;
    }

    @Override
    public void stop() {
        stop(() -> {
        });
    }

    @Override
    public void stop(Runnable callback) {
        if (!running) {
            callback.run();
            return;
        }
        running = false;
        pipeline.stop(drainTimeout);
        callback.run();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }
}