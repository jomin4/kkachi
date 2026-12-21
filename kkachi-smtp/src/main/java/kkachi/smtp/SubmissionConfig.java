package kkachi.smtp;

import java.time.Duration;
import java.util.Objects;
import javax.net.ssl.SSLContext;
import kkachi.common.Authenticator;

/**
 * Turns an {@link SmtpServer} into a submission port (RFC 6409; spec section 7.1): STARTTLS is
 * offered, AUTH is required before MAIL, and the sender must be the logged-in user.
 *
 * @param tls the server TLS context used for STARTTLS (RFC 3207)
 * @param authenticator checks AUTH credentials (RFC 4954)
 * @param authFailureDelay how long each failed AUTH waits before its reply
 */
public record SubmissionConfig(SSLContext tls, Authenticator authenticator, Duration authFailureDelay) {

    public SubmissionConfig {
        Objects.requireNonNull(tls, "tls");
        Objects.requireNonNull(authenticator, "authenticator");
        Objects.requireNonNull(authFailureDelay, "authFailureDelay");
    }
}
