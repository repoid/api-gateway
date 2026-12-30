package ir.bmi.traffic.logging;

public interface TrafficEventDestination {

    String name();

    TrafficEventSink sink();
}