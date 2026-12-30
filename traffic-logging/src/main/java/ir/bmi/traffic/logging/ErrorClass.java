package ir.bmi.traffic.logging;

public enum ErrorClass {
    NONE,
    CLIENT_ERROR,
    SERVER_ERROR,
    UPSTREAM_ERROR,
    TIMEOUT,
    CANCELLED
}