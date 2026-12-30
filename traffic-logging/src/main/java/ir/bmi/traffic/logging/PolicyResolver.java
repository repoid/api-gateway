package ir.bmi.traffic.logging;

import java.util.List;
import java.util.Objects;

public final class PolicyResolver {

    private PolicyResolver() {
    }

    public static CapturePolicy resolve(CapturePolicy base, CapturePolicy override) {
        Objects.requireNonNull(base, "base");
        if (override == null || override.equals(CapturePolicy.EMPTY)) {
            return base;
        }
        return new CapturePolicy(
                override.headersEnabled() != null ? override.headersEnabled() : base.headersEnabled(),
                override.headerAllowlist() != null ? override.headerAllowlist() : base.headerAllowlist(),
                override.bodiesEnabled() != null ? override.bodiesEnabled() : base.bodiesEnabled(),
                override.bodyCapBytes() != null ? override.bodyCapBytes() : base.bodyCapBytes());
    }

    public static boolean headersEnabled(CapturePolicy policy) {
        return policy != null && Boolean.TRUE.equals(policy.headersEnabled());
    }

    public static boolean bodiesEnabled(CapturePolicy policy) {
        return policy != null && Boolean.TRUE.equals(policy.bodiesEnabled());
    }

    public static List<String> effectiveAllowlist(CapturePolicy policy) {
        if (!headersEnabled(policy) || policy.headerAllowlist() == null) {
            return List.of();
        }
        return policy.headerAllowlist();
    }
}