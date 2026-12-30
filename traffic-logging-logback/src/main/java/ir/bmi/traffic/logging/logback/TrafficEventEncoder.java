package ir.bmi.traffic.logging.logback;

import ir.bmi.traffic.logging.TrafficEvent;

public interface TrafficEventEncoder {

    String encode(TrafficEvent event);
}