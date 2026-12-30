package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.ErrorClass;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

public final class ErrorClassifier {

    private static final int MAX_CAUSE_DEPTH = 10;

    private static final Set<String> UPSTREAM_ERROR_TYPES = Set.of(
            "java.net.ConnectException",
            "java.net.UnknownHostException",
            "java.net.SocketException",
            "java.net.NoRouteToHostException",
            "java.nio.channels.ClosedChannelException",
            "javax.net.ssl.SSLException",
            "javax.net.ssl.SSLHandshakeException",
            "reactor.netty.http.client.PrematureCloseException");

    private static final Set<String> TIMEOUT_TYPES = Set.of(
            "java.util.concurrent.TimeoutException",
            "java.net.SocketTimeoutException",
            "io.netty.handler.timeout.TimeoutException",
            "io.netty.handler.timeout.ReadTimeoutException",
            "io.netty.handler.timeout.WriteTimeoutException");

    private ErrorClassifier() {
    }

    public static ErrorClass classify(Throwable error, int responseStatus) {
        if (error != null) {
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Throwable current = error;
            for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
                if (!seen.add(current)) {
                    break;
                }
                ErrorClass classified = classifyCause(current);
                if (classified != null) {
                    return classified;
                }
                current = current.getCause() == current ? null : current.getCause();
            }
        }
        if (responseStatus >= 500) {
            return ErrorClass.SERVER_ERROR;
        }
        if (responseStatus >= 400) {
            return ErrorClass.CLIENT_ERROR;
        }
        return ErrorClass.NONE;
    }

    private static ErrorClass classifyCause(Throwable cause) {
        String type = cause.getClass().getName();
        if (TIMEOUT_TYPES.contains(type) || cause instanceof TimeoutException
                || cause instanceof SocketTimeoutException) {
            return ErrorClass.TIMEOUT;
        }
        if (UPSTREAM_ERROR_TYPES.contains(type) || cause instanceof ConnectException
                || cause instanceof UnknownHostException) {
            return ErrorClass.UPSTREAM_ERROR;
        }
        if (cause instanceof CancellationException) {
            return ErrorClass.CANCELLED;
        }
        return null;
    }
}