package ir.bmi.traffic.logging.logback;

import ch.qos.logback.classic.Logger;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(Logger.class)
@EnableConfigurationProperties(LogbackTrafficProperties.class)
@ConditionalOnProperty(prefix = "gateway-logging.logback", name = "enabled", havingValue = "true")
public class TrafficLoggingLogbackAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TrafficEventEncoder trafficEventEncoder(LogbackTrafficProperties properties) {
        return switch (properties.getFormat()) {
            case JSON -> new JsonTrafficEventEncoder();
            case TEXT -> new TextTrafficEventEncoder();
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public LogbackTrafficDestination logbackTrafficDestination(TrafficEventEncoder encoder,
                                                               LogbackTrafficProperties properties) {
        return new LogbackTrafficDestination(encoder, properties.getLoggerName());
    }
}