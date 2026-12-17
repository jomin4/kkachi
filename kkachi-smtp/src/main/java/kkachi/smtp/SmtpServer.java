package kkachi.smtp;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import kkachi.store.MailStore;

/** Listens for SMTP connections and runs one {@link SmtpSession} per connection (spec section 8.1). */
public final class SmtpServer implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("smtpd");
    /** Upper bound for {@link #close()} to wait for open sessions to end. */
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);
    /** Pause after a failed accept() before trying again. */
    private static final long ACCEPT_RETRY_MILLIS = 100;

    private final SmtpConfig config;
    private final RecipientPolicy policy;
    private final MailStore store;
    private final Set<SmtpSession> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicLong connectionCounter = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ServerSocket listener;
    private volatile Thread acceptThread;

    public SmtpServer(SmtpConfig config, RecipientPolicy policy, MailStore store) {
        this.config = config;
        this.policy = policy;
        this.store = store;
    }

    /** Binds the listener and runs the accept loop on a virtual thread; returns at once. */
    public void start() throws IOException {
        start(new ServerSocket(config.port(), 50, config.bindAddress()));
    }

    /** Runs the accept loop on an already bound listener (a seam for tests). */
    void start(ServerSocket socket) {
        listener = socket;
        acceptThread = Thread.ofVirtual().name("smtp-accept").start(() -> acceptLoop(socket));
    }

    /** The port actually bound (useful when configured as 0). */
    public int port() {
        return listener.getLocalPort();
    }

    private void acceptLoop(ServerSocket socket) {
        while (!socket.isClosed()) {
            Socket client;
            try {
                client = socket.accept();
            } catch (IOException e) {
                if (socket.isClosed()) {
                    return; // close() was called
                }
                // e.g. too many open files: the listener is still fine, so pause and keep going
                LOG.log(Level.WARNING, ": accept failed: {0}", e.toString());
                try {
                    Thread.sleep(ACCEPT_RETRY_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            SmtpSession session = new SmtpSession(
                    client, "c" + connectionCounter.incrementAndGet(), config, policy, store,
                    sessions::remove);
            sessions.add(session);
            if (closed.get()) {
                // close() may have taken its snapshot before this session was added
                session.shutdown();
            }
            Thread.ofVirtual().name("smtp-" + session.id()).start(session);
        }
    }

    /**
     * Stops listening, then tells every open session {@code 421 4.3.2} and closes it
     * (spec section 8.1). A delivery in progress finishes first, so that no recipient is left
     * out (spec section 7.5). Waits for the sessions to end, at most {@link #CLOSE_WAIT} in all.
     * Safe to call more than once.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        long deadline = System.nanoTime() + CLOSE_WAIT.toNanos();
        try {
            listener.close();
        } catch (IOException e) {
            LOG.log(Level.WARNING, ": closing listener failed: {0}", e.toString());
        }
        try {
            // Once the accept loop has ended, no session can be added any more.
            join(acceptThread, deadline);
            List<SmtpSession> open = List.copyOf(sessions);
            // In parallel: each shutdown may wait up to a second for a busy session.
            List<Thread> stoppers = open.stream()
                    .map(s -> Thread.ofVirtual().name("smtp-stop-" + s.id()).start(s::shutdown))
                    .toList();
            for (Thread stopper : stoppers) {
                join(stopper, deadline);
            }
            for (SmtpSession session : open) {
                session.awaitFinished(deadline);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void join(Thread thread, long deadlineNanos) throws InterruptedException {
        long left = deadlineNanos - System.nanoTime();
        if (thread != null && left > 0) {
            thread.join(Duration.ofNanos(left));
        }
    }
}
