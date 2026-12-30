package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.IdentityKind;
import org.springframework.web.server.ServerWebExchange;

public record ClientIdentity(IdentityKind kind, String value) {

    public static final ClientIdentity MISSING = new ClientIdentity(IdentityKind.MISSING, null);

    public ClientIdentity {
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        if (kind != IdentityKind.MISSING && (value == null || value.isBlank())) {
            throw new IllegalArgumentException("value must not be blank for kind " + kind);
        }
    }
}