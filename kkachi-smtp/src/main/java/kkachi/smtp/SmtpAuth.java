package kkachi.smtp;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.logging.Logger;
import kkachi.common.AddressSyntaxException;
import kkachi.common.Authenticator;
import kkachi.common.MailAddress;
import kkachi.common.net.LineTooLongException;

/**
 * The SMTP AUTH exchange on one connection (RFC 4954; spec section 7.4): mechanisms, 334
 * challenges and the failure count. It lives apart from {@link SmtpSession} so that the session
 * keeps only its command loop and the checks of when AUTH is allowed at all.
 */
final class SmtpAuth {

    private static final Logger LOG = Logger.getLogger("smtpd");
    /** Spec section 7.4: the third failed AUTH on one connection closes it. */
    private static final int MAX_AUTH_FAILURES = 3;
    /** RFC 4954 §4: the LOGIN mechanism's challenges, base64 of "Username:" and "Password:". */
    private static final String LOGIN_USERNAME = "VXNlcm5hbWU6";
    private static final String LOGIN_PASSWORD = "UGFzc3dvcmQ6";

    /** Sends one reply to the client. */
    @FunctionalInterface
    interface ReplySender {
        void send(Reply reply) throws IOException;
    }

    /** Reads one line from the client; empty at EOF. */
    @FunctionalInterface
    interface LineSource {
        Optional<String> readLine() throws IOException, LineTooLongException;
    }

    /**
     * What one AUTH command ended with.
     *
     * @param user the address logged in as, or null when this AUTH did not log in
     * @param keepGoing false when the session should end
     */
    record Result(MailAddress user, boolean keepGoing) {
        static final Result CONTINUE = new Result(null, true);
        static final Result END = new Result(null, false);
    }

    private final Authenticator authenticator;
    private final Duration failureDelay;
    private final String id;
    private final String hostname;
    private final ReplySender replies;
    private final LineSource lines;
    private final Supplier<String> clientIp;
    /** Failed AUTH attempts on this connection (spec section 7.4). */
    private int failures;

    SmtpAuth(Authenticator authenticator, Duration failureDelay, String id, String hostname,
            ReplySender replies, LineSource lines, Supplier<String> clientIp) {
        this.authenticator = authenticator;
        this.failureDelay = failureDelay;
        this.id = id;
        this.hostname = hostname;
        this.replies = replies;
        this.lines = lines;
        this.clientIp = clientIp;
    }

    /** RFC 3207 §4.2: STARTTLS forgets everything learned before TLS, the failure count too. */
    void reset() {
        failures = 0;
    }

    /**
     * Runs one AUTH command whose preconditions {@link SmtpSession} has already checked.
     *
     * @param arg the text after {@code AUTH}: the mechanism and an optional initial response
     */
    Result run(String arg) throws IOException {
        int space = arg.indexOf(' ');
        String mechanism = (space < 0 ? arg : arg.substring(0, space)).toUpperCase(Locale.ROOT);
        String initial = space < 0 ? null : arg.substring(space + 1).trim();
        try {
            return switch (mechanism) {
                case "PLAIN" -> authPlain(initial);
                case "LOGIN" -> authLogin(initial);
                default -> {
                    // RFC 4954 §4: 504 unrecognized authentication mechanism
                    replies.send(Reply.of(504, "5.5.4", "Unrecognized authentication type"));
                    yield Result.CONTINUE;
                }
            };
        } catch (AuthAborted e) {
            return e.endSession ? Result.END : Result.CONTINUE;
        }
    }

    /** PLAIN (RFC 4616): one response {@code authzid NUL authcid NUL passwd}. */
    private Result authPlain(String initial) throws IOException, AuthAborted {
        // RFC 4954 §4: without an initial response the server sends an empty challenge
        byte[] message = response(initial, "");
        Optional<SaslPlain> parsed = SaslPlain.parse(message);
        Arrays.fill(message, (byte) 0);
        if (parsed.isEmpty()) {
            return authFailed("PLAIN");
        }
        SaslPlain plain = parsed.get();
        try {
            Optional<MailAddress> user = authenticator.authenticate(plain.authcid(), plain.password());
            if (user.isEmpty() || !mayActAs(plain.authzid(), plain.authcid())) {
                return authFailed("PLAIN");
            }
            return authSucceeded("PLAIN", user.get());
        } finally {
            Arrays.fill(plain.password(), '\0');
        }
    }

    /**
     * RFC 4616 §2: an authzid other than the authcid asks to act as someone else, which Kkachi
     * does not allow (spec section 7.4). Same means the same {@link MailAddress#key()}.
     */
    private static boolean mayActAs(String authzid, String authcid) {
        if (authzid.isEmpty()) {
            return true;
        }
        try {
            return MailAddress.parse(authzid).key().equals(MailAddress.parse(authcid).key());
        } catch (AddressSyntaxException e) {
            return false;
        }
    }

    /** LOGIN (not standardized, widely used): username and password in two exchanges. */
    private Result authLogin(String initial) throws IOException, AuthAborted {
        byte[] name = response(initial, LOGIN_USERNAME);
        byte[] secret = response(null, LOGIN_PASSWORD);
        char[] password = null;
        try {
            String login = SaslPlain.decode(name, 0, name.length).toString();
            CharBuffer chars = SaslPlain.decode(secret, 0, secret.length);
            password = new char[chars.remaining()];
            chars.get(password);
            Arrays.fill(chars.array(), '\0');
            Optional<MailAddress> user = authenticator.authenticate(login, password);
            return user.isPresent() ? authSucceeded("LOGIN", user.get()) : authFailed("LOGIN");
        } catch (CharacterCodingException e) {
            return authFailed("LOGIN"); // not UTF-8: a bad credential like any other
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    /**
     * The decoded client response: the initial response from the AUTH line when there is one,
     * otherwise the line answering a {@code 334} challenge (RFC 4954 §4).
     */
    private byte[] response(String initial, String challenge) throws IOException, AuthAborted {
        String text = initial;
        if (text == null) {
            // RFC 4954 §4: 334 with a base64 challenge
            replies.send(Reply.of(334, null, challenge));
            Optional<String> line;
            try {
                line = lines.readLine();
            } catch (LineTooLongException e) {
                // RFC 4954 §4: exchange line over 12288 octets; 500 5.5.6 and the AUTH ends
                replies.send(Reply.of(500, "5.5.6", "Authentication Exchange line is too long"));
                throw new AuthAborted(false);
            } catch (SocketTimeoutException e) {
                // RFC 5321 §4.5.3.2: server timeout; 421 and close
                replies.send(Reply.of(421, "4.4.2", hostname + " Error: timeout exceeded"));
                throw new AuthAborted(true);
            }
            if (line.isEmpty()) {
                throw new AuthAborted(true); // EOF
            }
            text = line.get();
            LOG.info(() -> "[" + id + "] < ***");
            if (text.equals("*")) {
                // RFC 4954 §4: "*" cancels the exchange; 501
                replies.send(Reply.of(501, "5.0.0", "Authentication cancelled"));
                throw new AuthAborted(false);
            }
        }
        if (text.equals("=")) {
            return new byte[0]; // RFC 4954 §4: "=" is an empty response
        }
        try {
            return Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            // RFC 4954 §4: a response that is not base64 is rejected with 501
            replies.send(Reply.of(501, "5.5.2", "Cannot decode response"));
            throw new AuthAborted(false);
        }
    }

    private Result authSucceeded(String mechanism, MailAddress user) throws IOException {
        LOG.info(() -> "[" + id + "] auth ok: method=" + mechanism + ", user=" + user);
        // RFC 4954 §6: 235 authentication succeeded
        replies.send(Reply.of(235, "2.7.0", "Authentication successful"));
        return new Result(user, true);
    }

    /** A failed AUTH: wait, then 535; the third failure closes the connection instead. */
    private Result authFailed(String mechanism) throws IOException {
        failures++;
        // spec section 8: the login name is not logged (it may be a mistyped password)
        LOG.warning(() -> "[" + id + "] auth failed: method=" + mechanism + " from " + clientIp.get());
        try {
            Thread.sleep(failureDelay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.END;
        }
        if (failures >= MAX_AUTH_FAILURES) {
            // RFC 5321 §3.8: 421 and close; spec section 7.4: too many failures
            replies.send(Reply.of(421, "4.7.0", "Error: too many authentication failures"));
            return Result.END;
        }
        // RFC 4954 §6: 535 authentication credentials invalid (the reason is not told)
        replies.send(Reply.of(535, "5.7.8", "Authentication credentials invalid"));
        return Result.CONTINUE;
    }

    /** Ends an AUTH exchange whose reply has been sent (or that cannot get one). */
    private static final class AuthAborted extends Exception {
        private static final long serialVersionUID = 1L;
        final boolean endSession;

        AuthAborted(boolean endSession) {
            super(null, null, false, false);
            this.endSession = endSession;
        }
    }
}
