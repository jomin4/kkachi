package kkachi.common.net;

import java.io.IOException;
import java.net.InetAddress;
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

/**
 * Accepts TCP connections and runs one {@link Session} per connection on a virtual thread.
 * The protocol-specific part is supplied as a {@link SessionFactory}.
 */
public final class TcpServer implements AutoCloseable {

    /** Upper bound for {@link #close()} to wait for open sessions to end. */
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);
    /** Pause after a failed accept() before trying again. */
    private static final long ACCEPT_RETRY_MILLIS = 100;

    private final String name;
    private final String idPrefix;
    private final Logger log;
    private final SessionFactory factory;
    private final Set<Session> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicLong connectionCounter = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ServerSocket listener;
    private volatile Thread acceptThread;

    /**
     * @param name used in thread names, such as {@code smtp}
     * @param idPrefix prefix of the connection ids, such as {@code c}
     * @param log where accept and close problems are logged
     * @param factory creates the session for each accepted connection
     */
    public TcpServer(String name, String idPrefix, Logger log, SessionFactory factory) {
        this.name = name;
        this.idPrefix = idPrefix;
        this.log = log;
        this.factory = factory;
    }

    /** Binds the listener and runs the accept loop on a virtual thread; returns at once. */
    public void start(InetAddress bind, int port) throws IOException {
        start(new ServerSocket(port, 50, bind));
    }

    /** Runs the accept loop on an already bound listener (a seam for tests). */
    public void start(ServerSocket bound) {
        listener = bound;
        acceptThread = Thread.ofVirtual().name(name + "-accept").start(() -> acceptLoop(bound));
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
                log.log(Level.WARNING, ": accept failed: {0}", e.toString());
                try {
                    Thread.sleep(ACCEPT_RETRY_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            Session session = factory.create(
                    client, idPrefix + connectionCounter.incrementAndGet(), sessions::remove);
            sessions.add(session);
            if (closed.get()) {
                // close() may have taken its snapshot before this session was added
                session.shutdown();
            }
            Thread.ofVirtual().name(name + "-" + session.id()).start(session);
        }
    }

    /**
     * Stops listening, then shuts down every open session. Waits for the sessions to end, at
     * most 5 seconds in all. Safe to call more than once.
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
            log.log(Level.WARNING, ": closing listener failed: {0}", e.toString());
        }
        try {
            // Once the accept loop has ended, no session can be added any more.
            join(acceptThread, deadline);
            List<Session> open = List.copyOf(sessions);
            // In parallel: each shutdown may wait up to a second for a busy session.
            List<Thread> stoppers = open.stream()
                    .map(s -> Thread.ofVirtual().name(name + "-stop-" + s.id()).start(s::shutdown))
                    .toList();
            for (Thread stopper : stoppers) {
                join(stopper, deadline);
            }
            for (Session session : open) {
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
