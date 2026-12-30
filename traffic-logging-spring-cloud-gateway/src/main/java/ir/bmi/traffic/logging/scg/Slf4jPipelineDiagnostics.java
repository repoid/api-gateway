package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.PipelineDiagnostics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Slf4jPipelineDiagnostics implements PipelineDiagnostics {

    private static final Logger log = LoggerFactory.getLogger(Slf4jPipelineDiagnostics.class);

    @Override
    public void warn(String destination, String message) {
        log.warn("traffic-logging destination [{}]: {}", destination, message);
    }

    @Override
    public void error(String destination, String message, Throwable cause) {
        log.error("traffic-logging destination [{}]: {}", destination, message, cause);
    }
}