package ir.bmi.traffic.logging.logback;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class TrafficLoggingLogbackAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficLoggingLogbackAutoConfiguration.class));

    @Test
    void doesNotActivateByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(LogbackTrafficDestination.class));
    }

    @Test
    void activatesWhenEnabledWithTextFormat() {
        runner.withPropertyValues("gateway-logging.logback.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(LogbackTrafficDestination.class);
                    assertThat(context).hasSingleBean(TrafficEventEncoder.class);
                    assertThat(context.getBean(TrafficEventEncoder.class))
                            .isInstanceOf(TextTrafficEventEncoder.class);
                    assertThat(context.getBean(LogbackTrafficDestination.class).name()).isEqualTo("logback");
                });
    }

    @Test
    void selectsJsonEncoderByFormat() {
        runner.withPropertyValues("gateway-logging.logback.enabled=true",
                        "gateway-logging.logback.format=json")
                .run(context -> assertThat(context.getBean(TrafficEventEncoder.class))
                        .isInstanceOf(JsonTrafficEventEncoder.class));
    }

    @Test
    void bindsCustomLoggerName() {
        runner.withPropertyValues("gateway-logging.logback.enabled=true",
                        "gateway-logging.logback.logger-name=CUSTOM_TRAFFIC")
                .run(context -> {
                    LogbackTrafficProperties properties = context.getBean(LogbackTrafficProperties.class);
                    assertThat(properties.getLoggerName()).isEqualTo("CUSTOM_TRAFFIC");
                });
    }
}