package ir.bmi.traffic.logging.scg;

import java.util.UUID;
import java.util.regex.Pattern;

public final class CorrelationIds {

    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$");

    private CorrelationIds() {
    }

    public static String sanitize(String value) {
        if (value != null && VALID.matcher(value).matches()) {
            return value;
        }
        return UUID.randomUUID().toString();
    }
}