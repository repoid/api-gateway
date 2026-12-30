package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.OverflowPolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "gateway-logging.traffic")
public class GatewayTrafficProperties {

    private boolean enabled = false;
    private final Correlation correlation = new Correlation();
    private final Queue queue = new Queue();
    private final Batch batch = new Batch();
    private final Retry retry = new Retry();
    private final Shutdown shutdown = new Shutdown();
    private final Policy policy = new Policy();
    private final Map<String, RoutePolicy> routes = new LinkedHashMap<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Correlation getCorrelation() {
        return correlation;
    }

    public Queue getQueue() {
        return queue;
    }

    public Batch getBatch() {
        return batch;
    }

    public Retry getRetry() {
        return retry;
    }

    public Shutdown getShutdown() {
        return shutdown;
    }

    public Policy getPolicy() {
        return policy;
    }

    public Map<String, RoutePolicy> getRoutes() {
        return routes;
    }

    public void validate() {
        List<String> problems = new ArrayList<>();
        if (correlation.getHeaderName() == null || correlation.getHeaderName().isBlank()) {
            problems.add("gateway-logging.traffic.correlation.header-name must not be blank");
        }
        if (queue.getCapacity() <= 0) {
            problems.add("gateway-logging.traffic.queue.capacity must be positive");
        }
        if (queue.getOverflowPolicy() == OverflowPolicy.BLOCK) {
            problems.add("gateway-logging.traffic.queue.overflow-policy BLOCK is not allowed; "
                    + "use DROP_NEWEST or DROP_OLDEST to avoid blocking event-loop threads");
        }
        if (batch.getSize() <= 0) {
            problems.add("gateway-logging.traffic.batch.size must be positive");
        }
        if (batch.getMaxDelay() == null || batch.getMaxDelay().isZero() || batch.getMaxDelay().isNegative()) {
            problems.add("gateway-logging.traffic.batch.max-delay must be positive");
        }
        if (retry.getMaxAttempts() <= 0) {
            problems.add("gateway-logging.traffic.retry.max-attempts must be positive");
        }
        if (retry.getInitialBackoff() == null || retry.getInitialBackoff().isZero()
                || retry.getInitialBackoff().isNegative()) {
            problems.add("gateway-logging.traffic.retry.initial-backoff must be positive");
        }
        if (retry.getMaxBackoff() == null || retry.getMaxBackoff().isZero()
                || retry.getMaxBackoff().isNegative()) {
            problems.add("gateway-logging.traffic.retry.max-backoff must be positive");
        }
        if (shutdown.getDrainTimeout() == null || shutdown.getDrainTimeout().isNegative()) {
            problems.add("gateway-logging.traffic.shutdown.drain-timeout must not be negative");
        }
        validatePolicy("gateway-logging.traffic.policy", policy, problems);
        routes.forEach((routeId, routePolicy) ->
                validatePolicy("gateway-logging.traffic.routes." + routeId, routePolicy, problems));
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Invalid gateway-logging.traffic configuration: " + problems);
        }
    }

    private static void validatePolicy(String prefix, PolicyLike policy, List<String> problems) {
        if (Boolean.TRUE.equals(policy.getBodiesEnabled())) {
            problems.add(prefix + ".bodies-enabled is not supported; request/response body capture is disabled");
        }
        if (Boolean.TRUE.equals(policy.getHeadersEnabled())
                && (policy.getHeaderAllowlist() == null || policy.getHeaderAllowlist().isEmpty())) {
            problems.add(prefix + ".header-allowlist must not be empty when headers-enabled is true");
        }
        if (policy.getHeaderAllowlist() != null) {
            for (String header : policy.getHeaderAllowlist()) {
                if (header == null || header.isBlank()) {
                    problems.add(prefix + ".header-allowlist must not contain blank entries");
                } else if (GatewayTrafficGlobalFilter.DENIED_HEADERS.contains(header.toLowerCase())) {
                    problems.add(prefix + ".header-allowlist must not contain sensitive header: " + header);
                }
            }
        }
    }

    private interface PolicyLike {
        Boolean getHeadersEnabled();

        List<String> getHeaderAllowlist();

        Boolean getBodiesEnabled();
    }

    public static class Correlation {

        private String headerName = "X-Correlation-Id";

        public String getHeaderName() {
            return headerName;
        }

        public void setHeaderName(String headerName) {
            this.headerName = headerName;
        }
    }

    public static class Queue {

        private int capacity = 10_000;
        private OverflowPolicy overflowPolicy = OverflowPolicy.DROP_NEWEST;

        public int getCapacity() {
            return capacity;
        }

        public void setCapacity(int capacity) {
            this.capacity = capacity;
        }

        public OverflowPolicy getOverflowPolicy() {
            return overflowPolicy;
        }

        public void setOverflowPolicy(OverflowPolicy overflowPolicy) {
            this.overflowPolicy = overflowPolicy;
        }
    }

    public static class Batch {

        private int size = 200;
        private Duration maxDelay = Duration.ofMillis(250);

        public int getSize() {
            return size;
        }

        public void setSize(int size) {
            this.size = size;
        }

        public Duration getMaxDelay() {
            return maxDelay;
        }

        public void setMaxDelay(Duration maxDelay) {
            this.maxDelay = maxDelay;
        }
    }

    public static class Retry {

        private int maxAttempts = 3;
        private Duration initialBackoff = Duration.ofMillis(100);
        private Duration maxBackoff = Duration.ofSeconds(2);

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getInitialBackoff() {
            return initialBackoff;
        }

        public void setInitialBackoff(Duration initialBackoff) {
            this.initialBackoff = initialBackoff;
        }

        public Duration getMaxBackoff() {
            return maxBackoff;
        }

        public void setMaxBackoff(Duration maxBackoff) {
            this.maxBackoff = maxBackoff;
        }
    }

    public static class Shutdown {

        private Duration drainTimeout = Duration.ofSeconds(10);

        public Duration getDrainTimeout() {
            return drainTimeout;
        }

        public void setDrainTimeout(Duration drainTimeout) {
            this.drainTimeout = drainTimeout;
        }
    }

    public static class Policy implements PolicyLike {

        private Boolean headersEnabled = false;
        private List<String> headerAllowlist = new ArrayList<>();
        private Boolean bodiesEnabled = false;

        @Override
        public Boolean getHeadersEnabled() {
            return headersEnabled;
        }

        public void setHeadersEnabled(Boolean headersEnabled) {
            this.headersEnabled = headersEnabled;
        }

        @Override
        public List<String> getHeaderAllowlist() {
            return headerAllowlist;
        }

        public void setHeaderAllowlist(List<String> headerAllowlist) {
            this.headerAllowlist = headerAllowlist;
        }

        @Override
        public Boolean getBodiesEnabled() {
            return bodiesEnabled;
        }

        public void setBodiesEnabled(Boolean bodiesEnabled) {
            this.bodiesEnabled = bodiesEnabled;
        }
    }

    public static class RoutePolicy implements PolicyLike {

        private Boolean headersEnabled;
        private List<String> headerAllowlist;
        private Boolean bodiesEnabled = false;

        @Override
        public Boolean getHeadersEnabled() {
            return headersEnabled;
        }

        public void setHeadersEnabled(Boolean headersEnabled) {
            this.headersEnabled = headersEnabled;
        }

        @Override
        public List<String> getHeaderAllowlist() {
            return headerAllowlist;
        }

        public void setHeaderAllowlist(List<String> headerAllowlist) {
            this.headerAllowlist = headerAllowlist;
        }

        @Override
        public Boolean getBodiesEnabled() {
            return bodiesEnabled;
        }

        public void setBodiesEnabled(Boolean bodiesEnabled) {
            this.bodiesEnabled = bodiesEnabled;
        }
    }
}