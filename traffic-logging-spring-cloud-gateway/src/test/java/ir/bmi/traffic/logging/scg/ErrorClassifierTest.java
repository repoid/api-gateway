package ir.bmi.traffic.logging.scg;

import ir.bmi.traffic.logging.ErrorClass;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorClassifierTest {

    @Test
    void classifiesTimeouts() {
        assertThat(ErrorClassifier.classify(new TimeoutException(), 0)).isEqualTo(ErrorClass.TIMEOUT);
        assertThat(ErrorClassifier.classify(new SocketTimeoutException(), 0)).isEqualTo(ErrorClass.TIMEOUT);
        assertThat(ErrorClassifier.classify(
                new IOException(new SocketTimeoutException("read timed out")), 0))
                .isEqualTo(ErrorClass.TIMEOUT);
    }

    @Test
    void classifiesUpstreamErrors() {
        assertThat(ErrorClassifier.classify(new ConnectException(), 0)).isEqualTo(ErrorClass.UPSTREAM_ERROR);
        assertThat(ErrorClassifier.classify(new UnknownHostException(), 0)).isEqualTo(ErrorClass.UPSTREAM_ERROR);
        assertThat(ErrorClassifier.classify(new RuntimeException(new ConnectException()), 0))
                .isEqualTo(ErrorClass.UPSTREAM_ERROR);
    }

    @Test
    void classifiesCancellation() {
        assertThat(ErrorClassifier.classify(new CancellationException(), 0)).isEqualTo(ErrorClass.CANCELLED);
    }

    @Test
    void fallsBackToResponseStatus() {
        assertThat(ErrorClassifier.classify(null, 200)).isEqualTo(ErrorClass.NONE);
        assertThat(ErrorClassifier.classify(null, 404)).isEqualTo(ErrorClass.CLIENT_ERROR);
        assertThat(ErrorClassifier.classify(null, 502)).isEqualTo(ErrorClass.SERVER_ERROR);
        assertThat(ErrorClassifier.classify(new IllegalStateException("boom"), 503))
                .isEqualTo(ErrorClass.SERVER_ERROR);
    }

    @Test
    void handlesCauseCycles() {
        IOException a = new IOException("a");
        IOException b = new IOException("b", a);
        a.initCause(b);
        assertThat(ErrorClassifier.classify(a, 0)).isEqualTo(ErrorClass.NONE);
    }
}