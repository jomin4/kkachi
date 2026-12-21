package kkachi.smtp;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.Objects;
import java.util.logging.Logger;
import kkachi.common.net.TcpServer;
import kkachi.store.MailStore;

/**
 * Listens for SMTP connections and runs one {@link SmtpSession} per connection (spec section 8.1).
 * The accept loop and shutdown handling live in {@link TcpServer}.
 */
public final class SmtpServer implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("smtpd");

    private final SmtpConfig config;
    private final TcpServer tcp;

    /** The MTA port (spec section 7.6): no STARTTLS, no AUTH, exactly as in v0.3. */
    public SmtpServer(SmtpConfig config, RecipientPolicy policy, MailStore store) {
        this(config, policy, store, null, "smtp", "c");
    }

    /** The submission port (RFC 6409; spec section 7.1): STARTTLS, then AUTH. */
    public SmtpServer(SmtpConfig config, RecipientPolicy policy, MailStore store,
            SubmissionConfig submission) {
        // Own id prefix ([s1]) so that log lines of the two ports never share an id.
        this(config, policy, store, Objects.requireNonNull(submission, "submission"), "submission", "s");
    }

    private SmtpServer(SmtpConfig config, RecipientPolicy policy, MailStore store,
            SubmissionConfig submission, String name, String idPrefix) {
        this.config = config;
        this.tcp = new TcpServer(name, idPrefix, LOG,
                (socket, id, onFinished) ->
                        new SmtpSession(socket, id, config, policy, store, submission, onFinished));
    }

    /** Binds the listener and runs the accept loop on a virtual thread; returns at once. */
    public void start() throws IOException {
        tcp.start(config.bindAddress(), config.port());
    }

    /** Runs the accept loop on an already bound listener (a seam for tests). */
    void start(ServerSocket socket) {
        tcp.start(socket);
    }

    /** The port actually bound (useful when configured as 0). */
    public int port() {
        return tcp.port();
    }

    /**
     * Stops listening, then tells every open session {@code 421 4.3.2} and closes it
     * (spec section 8.1). A delivery in progress finishes first, so that no recipient is left
     * out (spec section 7.5). Waits for the sessions to end, at most 5 seconds in all.
     * Safe to call more than once.
     */
    @Override
    public void close() {
        tcp.close();
    }
}
