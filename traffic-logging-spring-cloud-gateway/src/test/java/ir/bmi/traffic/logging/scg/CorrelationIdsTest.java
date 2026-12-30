package ir.bmi.traffic.logging.scg;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CorrelationIdsTest {

    @Test
    void acceptsWellFormedIds() {
        assertThat(CorrelationIds.sanitize("corr-123")).isEqualTo("corr-123");
        assertThat(CorrelationIds.sanitize("abc.def_ghi:jkl")).isEqualTo("abc.def_ghi:jkl");
        assertThat(CorrelationIds.sanitize("A")).isEqualTo("A");
    }

    @Test
    void rejectsMalformedIdsWithFreshUuid() {
        String sanitized = CorrelationIds.sanitize("bad id!");
        assertThat(sanitized).hasSize(36);
        assertThat(CorrelationIds.sanitize("")).hasSize(36);
        assertThat(CorrelationIds.sanitize(null)).hasSize(36);
        assertThat(CorrelationIds.sanitize("-leading-dash")).hasSize(36);
        assertThat(CorrelationIds.sanitize("x".repeat(65))).hasSize(36);
        assertThat(CorrelationIds.sanitize("id\nwith newline")).hasSize(36);
    }
}