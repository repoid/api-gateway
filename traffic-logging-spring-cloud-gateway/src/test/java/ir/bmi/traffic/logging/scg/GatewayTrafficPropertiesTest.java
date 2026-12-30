package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.OverflowPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayTrafficPropertiesTest {

    @Test
    void defaultsAreValid() {
        assertThatCode(new GatewayTrafficProperties()::validate).doesNotThrowAnyException();
    }

    @Test
    void rejectsBlockOverflowPolicy() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getQueue().setOverflowPolicy(OverflowPolicy.BLOCK);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BLOCK");
    }

    @Test
    void rejectsBodyCapture() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getPolicy().setBodiesEnabled(true);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bodies-enabled");
    }

    @Test
    void rejectsHeadersEnabledWithEmptyAllowlist() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getPolicy().setHeadersEnabled(true);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("header-allowlist");
    }

    @Test
    void rejectsSensitiveHeaderInAllowlist() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getPolicy().setHeadersEnabled(true);
        properties.getPolicy().setHeaderAllowlist(List.of("X-Tenant-Id", "Authorization"));
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Authorization");
    }

    @Test
    void rejectsRoutePolicyWithBodyCapture() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        GatewayTrafficProperties.RoutePolicy routePolicy = new GatewayTrafficProperties.RoutePolicy();
        routePolicy.setBodiesEnabled(true);
        properties.getRoutes().put("some-route", routePolicy);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("routes.some-route");
    }

    @Test
    void acceptsHeadersWithSafeAllowlist() {
        GatewayTrafficProperties properties = new GatewayTrafficProperties();
        properties.getPolicy().setHeadersEnabled(true);
        properties.getPolicy().setHeaderAllowlist(List.of("X-Tenant-Id", "x-tenant-id"));
        assertThatCode(properties::validate).doesNotThrowAnyException();
    }
}