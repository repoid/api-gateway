package ir.bmi.traffic.logging;

import java.util.List;

public record CapturePolicy(
        Boolean headersEnabled,
        List<String> headerAllowlist,
        Boolean bodiesEnabled,
        Integer bodyCapBytes) {

    public static final CapturePolicy EMPTY = new CapturePolicy(null, null, null, null);

    public CapturePolicy {
        if (headerAllowlist != null) {
            headerAllowlist = headerAllowlist.stream()
                    .filter(name -> name != null && !name.isBlank())
                    .map(name -> name.toLowerCase())
                    .distinct()
                    .toList();
        }
    }
}