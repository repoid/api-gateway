package ir.bmi.traffic.logging;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyResolverTest {

    @Test
    void nullOverrideReturnsBase() {
        CapturePolicy base = new CapturePolicy(true, List.of("x-request-id"), false, 1024);
        assertThat(PolicyResolver.resolve(base, null)).isSameAs(base);
    }

    @Test
    void emptyOverrideReturnsBase() {
        CapturePolicy base = new CapturePolicy(true, List.of("x-request-id"), false, 1024);
        assertThat(PolicyResolver.resolve(base, CapturePolicy.EMPTY)).isSameAs(base);
    }

    @Test
    void mergesFieldByField() {
        CapturePolicy base = new CapturePolicy(true, List.of("x-request-id"), false, 1024);
        CapturePolicy override = new CapturePolicy(null, List.of("x-tenant"), null, 2048);

        CapturePolicy resolved = PolicyResolver.resolve(base, override);

        assertThat(resolved.headersEnabled()).isTrue();
        assertThat(resolved.headerAllowlist()).containsExactly("x-tenant");
        assertThat(resolved.bodiesEnabled()).isFalse();
        assertThat(resolved.bodyCapBytes()).isEqualTo(2048);
    }

    @Test
    void overrideCanDisableHeaders() {
        CapturePolicy base = new CapturePolicy(true, List.of("x-request-id"), false, 1024);
        CapturePolicy override = new CapturePolicy(false, null, null, null);

        CapturePolicy resolved = PolicyResolver.resolve(base, override);

        assertThat(resolved.headersEnabled()).isFalse();
        assertThat(PolicyResolver.effectiveAllowlist(resolved)).isEmpty();
    }

    @Test
    void allowlistIsNormalizedToLowerDistinctNonBlank() {
        CapturePolicy policy = new CapturePolicy(true, List.of("X-Request-Id", "x-request-id", " ", "X-Tenant"), false, null);
        assertThat(policy.headerAllowlist()).containsExactly("x-request-id", "x-tenant");
    }

    @Test
    void effectiveAllowlistRequiresHeadersEnabled() {
        CapturePolicy disabled = new CapturePolicy(false, List.of("x-request-id"), false, null);
        assertThat(PolicyResolver.effectiveAllowlist(disabled)).isEmpty();
        assertThat(PolicyResolver.headersEnabled(disabled)).isFalse();
    }

    @Test
    void bodiesEnabledReflectsPolicy() {
        assertThat(PolicyResolver.bodiesEnabled(new CapturePolicy(null, null, true, null))).isTrue();
        assertThat(PolicyResolver.bodiesEnabled(CapturePolicy.EMPTY)).isFalse();
    }
}