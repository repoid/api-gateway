package ir.bmi.traffic.logging;

public record CaptureFlags(boolean headersCaptured, boolean bodyCaptured, boolean redacted) {

    public static final CaptureFlags NONE = new CaptureFlags(false, false, false);
}