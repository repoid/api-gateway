package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.ErrorClass;
import ir.bmi.traffic.logging.IdentityKind;
import ir.bmi.traffic.logging.OverflowPolicy;
import ir.bmi.traffic.logging.TrafficEvent;
import ir.bmi.traffic.logging.TrafficEventDestination;
import ir.bmi.traffic.logging.TrafficEventSink;
import ir.bmi.traffic.logging.TrafficLoggingPipeline;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayTrafficGlobalFilterTest {

    private final List<TrafficEvent> events = new CopyOnWriteArrayList<>();

    private TrafficLoggingPipeline pipeline;

    private GatewayTrafficGlobalFilter filter(GatewayTrafficProperties properties) {
        pipeline = new TrafficLoggingPipeline(
                List.of(new TestDestination()),
                new ir.bmi.traffic.logging.PipelineSettings.Builder()
                        .queueCapacity(100)
                        .batchSize(10)
                        .maxDelay(Duration.ofMillis(5))
                        .initialBackoff(Duration.ofMillis(1))
                        .maxBackoff(Duration.ofMillis(2))
                        .drainTimeout(Duration.ofSeconds(5))
                        .build(),
                null, null);
        pipeline.start();
        return new GatewayTrafficGlobalFilter(properties, pipeline, null, List.of());
    }

    private void stopPipeline() {
        pipeline.stop(Duration.ofSeconds(5));
    }

    private final class TestDestination implements TrafficEventDestination {

        @Override
        public String name() {
            return "test";
        }

        @Override
        public TrafficEventSink sink() {
            return new TrafficEventSink() {
                @Override
                public void writeBatch(List<TrafficEvent> batch) {
                    events.addAll(batch);
                }

                @Override
                public void flush(Duration timeout) {
                }

                @Override
                public void close(Duration timeout) {
                }
            };
        }
    }

    private static Route route(String id) {
        return Route.async().id(id).uri("http://upstream.example:9000").predicate(exchange -> true).build();
    }

    private static MockServerWebExchange exchange(MockServerHttpRequest request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route("test-route"));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                URI.create("http://upstream.example:9000" + request.getURI().getRawPath()));
        return exchange;
    }

    private static GatewayFilterChain chain(Mono<Void> result) {
        return ignored -> result;
    }

    @Test
    void emitsEventOnSuccess() {
        GatewayTrafficGlobalFilter filter = filter(new GatewayTrafficProperties());
        MockServerWebExchange exchange = exchange(
                MockServerHttpRequest.get("/api/atm/inquiries")
                        .header("X-Correlation-Id", "corr-42")
                        .build());
        exchange.getResponse().setStatusCode(HttpStatusCode.valueOf(200));
        exchange.getResponse().setComplete();

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        TrafficEvent event = events.getFirst();
        assertThat(event.routeId()).isEqualTo("test-route");
        assertThat(event.method()).isEqualTo("GET");
        assertThat(event.path()).isEqualTo("/api/atm/inquiries");
        assertThat(event.responseStatus()).isEqualTo(200);
        assertThat(event.upstream()).isEqualTo("upstream.example:9000");
        assertThat(event.correlationId()).isEqualTo("corr-42");
        assertThat(event.errorClass()).isEqualTo(ErrorClass.NONE);
        assertThat(event.durationNanos()).isPositive();
        assertThat(event.identityKind()).isEqualTo(IdentityKind.MISSING);
    }

    @Test
    void emitsEventOnErrorWithUpstreamClassification() {
        GatewayTrafficGlobalFilter filter = filter(new GatewayTrafficProperties());
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.post("/api/atm/withdraw").build());

        filter.filter(exchange, chain(Mono.error(new ConnectException("connection refused"))))
                .onErrorResume(error -> Mono.empty())
                .block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().errorClass()).isEqualTo(ErrorClass.UPSTREAM_ERROR);
        assertThat(events.getFirst().responseStatus()).isZero();
    }

    @Test
    void emitsCancelledEventWhenSubscriptionDisposed() {
        GatewayTrafficGlobalFilter filter = filter(new GatewayTrafficProperties());
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/atm/slow").build());

        filter.filter(exchange, chain(Mono.never())).subscribe().dispose();
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().errorClass()).isEqualTo(ErrorClass.CANCELLED);
    }

    @Test
    void capturesAllowlistedHeadersAndSkipsDeniedOnes() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getPolicy().setHeadersEnabled(true);
        properties.getPolicy().setHeaderAllowlist(List.of("x-tenant-id", "authorization", "cookie"));
        GatewayTrafficGlobalFilter filter = filter(properties);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/atm/inquiries")
                .header("X-Tenant-Id", "acme")
                .header("Authorization", "Bearer secret")
                .header("Cookie", "session=secret")
                .build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        TrafficEvent event = events.getFirst();
        assertThat(event.capturedHeaders()).containsOnlyKeys("x-tenant-id");
        assertThat(event.capturedHeaders()).containsEntry("x-tenant-id", "acme");
        assertThat(event.captureFlags().headersCaptured()).isTrue();
        assertThat(event.captureFlags().bodyCaptured()).isFalse();
    }

    @Test
    void routePolicyOverridesBasePolicy() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        GatewayTrafficProperties.RoutePolicy routePolicy = new GatewayTrafficProperties.RoutePolicy();
        routePolicy.setHeadersEnabled(true);
        routePolicy.setHeaderAllowlist(List.of("x-route-header"));
        properties.getRoutes().put("test-route", routePolicy);
        GatewayTrafficGlobalFilter filter = filter(properties);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/atm/inquiries")
                .header("X-Route-Header", "routed")
                .header("X-Other-Header", "ignored")
                .build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().capturedHeaders()).containsOnlyKeys("x-route-header");
    }

    @Test
    void recordsAssertedIdentityFromHeader() {
        pipeline = new TrafficLoggingPipeline(
                List.of(new TestDestination()),
                new ir.bmi.traffic.logging.PipelineSettings.Builder()
                        .queueCapacity(100)
                        .batchSize(10)
                        .maxDelay(Duration.ofMillis(5))
                        .initialBackoff(Duration.ofMillis(1))
                        .maxBackoff(Duration.ofMillis(2))
                        .drainTimeout(Duration.ofSeconds(5))
                        .build(),
                null, null);
        pipeline.start();
        GatewayTrafficGlobalFilter filter = new GatewayTrafficGlobalFilter(
                new GatewayTrafficProperties(), pipeline,
                new TrafficLoggingScgAutoConfiguration.HeaderClientIdentityProvider(), List.of());
        MockServerWebExchange exchange = exchange(
                MockServerHttpRequest.get("/api/atm/inquiries")
                        .header("X-Client-Id", "terminal-42")
                        .build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().identityKind()).isEqualTo(IdentityKind.ASSERTED_UNVERIFIED);
        assertThat(events.getFirst().identityValue()).isEqualTo("terminal-42");
    }

    @Test
    void sanitizesInvalidCorrelationId() {
        GatewayTrafficGlobalFilter filter = filter(new GatewayTrafficProperties());
        MockServerWebExchange exchange = exchange(
                MockServerHttpRequest.get("/api/atm/inquiries")
                        .header("X-Correlation-Id", "bad id!")
                        .build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().correlationId()).hasSize(36);
    }

    @Test
    void usesDefaultCorrelationHeaderName() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getCorrelation().setHeaderName("X-Request-Id");
        GatewayTrafficGlobalFilter filter = filter(properties);
        MockServerWebExchange exchange = exchange(
                MockServerHttpRequest.get("/api/atm/inquiries")
                        .header("X-Request-Id", "req-7")
                        .build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events.getFirst().correlationId()).isEqualTo("req-7");
    }

    @Test
    void runsAtHighestPrecedence() {
        GatewayTrafficGlobalFilter filter = filter(new GatewayTrafficProperties());
        assertThat(filter.getOrder()).isEqualTo(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
    }

    @Test
    void emitsEventWithMissingIdentityWhenIdentityProviderFails() {
        pipeline = new TrafficLoggingPipeline(
                List.of(new TestDestination()),
                new ir.bmi.traffic.logging.PipelineSettings.Builder()
                        .queueCapacity(100)
                        .batchSize(10)
                        .maxDelay(Duration.ofMillis(5))
                        .initialBackoff(Duration.ofMillis(1))
                        .maxBackoff(Duration.ofMillis(2))
                        .drainTimeout(Duration.ofSeconds(5))
                        .build(),
                null, null);
        pipeline.start();
        GatewayTrafficGlobalFilter filter = new GatewayTrafficGlobalFilter(
                new GatewayTrafficProperties(), pipeline,
                exchange -> {
                    throw new IllegalStateException("identity provider exploded");
                }, List.of());
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/atm/inquiries").build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().identityKind()).isEqualTo(IdentityKind.MISSING);
        assertThat(events.getFirst().identityValue()).isNull();
    }

    @Test
    void emitsEventWhenEnricherFails() {
        pipeline = new TrafficLoggingPipeline(
                List.of(new TestDestination()),
                new ir.bmi.traffic.logging.PipelineSettings.Builder()
                        .queueCapacity(100)
                        .batchSize(10)
                        .maxDelay(Duration.ofMillis(5))
                        .initialBackoff(Duration.ofMillis(1))
                        .maxBackoff(Duration.ofMillis(2))
                        .drainTimeout(Duration.ofSeconds(5))
                        .build(),
                null, null);
        pipeline.start();
        TrafficEventEnricher failing = (builder, exchange) -> {
            throw new IllegalStateException("enricher exploded");
        };
        TrafficEventEnricher working = (builder, exchange) -> builder.traceId("trace-from-enricher");
        GatewayTrafficGlobalFilter filter = new GatewayTrafficGlobalFilter(
                new GatewayTrafficProperties(), pipeline, null, List.of(failing, working));
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/atm/inquiries").build());

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().traceId()).isEqualTo("trace-from-enricher");
    }

    @Test
    void upstreamOmitsCredentialsFromUri() {
        GatewayTrafficGlobalFilter filter = filter(new GatewayTrafficProperties());
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/atm/inquiries").build());
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route("test-route"));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                URI.create("http://user:pass@upstream.example:9000/api/atm/inquiries"));
        exchange.getResponse().setStatusCode(HttpStatusCode.valueOf(200));
        exchange.getResponse().setComplete();

        filter.filter(exchange, chain(Mono.empty())).block(Duration.ofSeconds(5));
        stopPipeline();

        assertThat(events.getFirst().upstream()).isEqualTo("upstream.example:9000");
    }
}