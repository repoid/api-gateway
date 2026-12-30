package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.TrafficEvent;
import org.springframework.web.server.ServerWebExchange;

public interface TrafficEventEnricher {

    void enrich(TrafficEvent.Builder builder, ServerWebExchange exchange);
}