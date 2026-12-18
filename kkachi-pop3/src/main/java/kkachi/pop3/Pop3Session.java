package kkachi.pop3;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import kkachi.common.Authenticator;
import kkachi.common.MailAddress;
import kkachi.common.net.CommandLineReader;
import kkachi.common.net.LineTooLongException;
import kkachi.common.net.Session;
import kkachi.store.MailStoreException;
import kkachi.store.Mailbox;
import kkachi.store.MailboxLockedException;
import kkachi.store.MailboxMessage;
import kkachi.store.MailboxStore;

/** One POP3 conversation over one socket (spec sections 8.1 to 8.3). */
final class Pop3Session implements Session {

    /** RFC 1939 §3: the three session states. */
    private enum State { AUTHORIZATION, TRANSACTION, UPDATE }

    private static final Logger LOG = Logger.getLogger("pop3d");
    /** How long {@link #shutdown()} waits for a reply in progress to finish. */
    private static final long LOCK_WAIT_MILLIS = 1000;
    /** How long the shutdown write may block before the socket is closed. */
    private static final long SHUTDOWN_WRITE_MILLIS = 1000;
    /** RFC 2449 §4: command line is at most 255 octets including CRLF. */
    private static final int MAX_COMMAND_LINE = 255;

    private final Socket socket;
    private final String id;
    private final Pop3Config config;
    private final Authenticator authenticator;
    private final MailboxStore store;
    private final Consumer<Session> onFinished;
    private final String peer;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final CountDownLatch finished = new CountDownLatch(1);
    private volatile boolean closed;
    private int commandCount;

    private State state = State.AUTHORIZATION;
    private String pendingUser;
    private int authFailures;
    private Mailbox mailbox;

    Pop3Session(Socket socket, String id, Pop3Config config, Authenticator authenticator,
            MailboxStore store, Consumer<Session> onFinished) {
        this.socket = socket;
        this.id = id;
        this.config = config;
        this.authenticator = authenticator;
        this.store = store;
        this.onFinished = onFinished;
        this.peer = describePeer(socket);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public void run() {
        LOG.info(() -> "[" + id + "] connect from " + peer);
        try {
            socket.setSoTimeout((int) config.timeout().toMillis());
            CommandLineReader reader = new CommandLineReader(
                    new BufferedInputStream(socket.getInputStream()), MAX_COMMAND_LINE);
            // RFC 1939 §4: the server greets with a positive status indicator
            send("+OK Kkachi POP3 ready");
            converse(reader);
        } catch (IOException e) {
            // client dropped or we were shut down: end quietly
        } finally {
            // The lock must be released whatever happened (RFC 1939 §8: no update without QUIT).
            if (mailbox != null) {
                mailbox.close();
            }
            closeSocket();
            onFinished.accept(this);
            LOG.info(() -> "[" + id + "] disconnect from " + peer + " commands=" + commandCount);
            finished.countDown();
        }
    }

    /**
     * Waits until {@link #run()} has ended or {@code deadlineNanos} (a {@link System#nanoTime()}
     * value) has passed.
     */
    @Override
    public void awaitFinished(long deadlineNanos) throws InterruptedException {
        finished.await(deadlineNanos - System.nanoTime(), TimeUnit.NANOSECONDS);
    }

    private void converse(CommandLineReader reader) throws IOException {
        while (true) {
            Optional<String> line;
            try {
                line = reader.readLine();
            } catch (LineTooLongException e) {
                // RFC 2449 §4: commands are limited to 255 octets; the session goes on
                send("-ERR line too long");
                continue;
            } catch (SocketTimeoutException e) {
                // RFC 1939 §3: autologout after inactivity; the update state is not entered
                send("-ERR autologout: idle too long");
                return;
            }
            if (line.isEmpty()) {
                return; // EOF: no QUIT, so nothing is deleted
            }
            commandCount++;
            String text = line.get();
            LOG.info(() -> "[" + id + "] < " + logged(text));
            if (!dispatch(text)) {
                return;
            }
        }
    }

    /** Handles one command line; returns false when the session should end. */
    private boolean dispatch(String text) throws IOException {
        int space = text.indexOf(' ');
        String verb = (space < 0 ? text : text.substring(0, space)).toUpperCase(Locale.ROOT);
        String arg = space < 0 ? "" : text.substring(space + 1);
        switch (verb) {
            // RFC 2449 §5: CAPA is valid in both states
            case "CAPA" -> capa();
            case "QUIT" -> {
                return quit();
            }
            case "USER" -> user(arg);
            case "PASS" -> {
                return pass(arg);
            }
            // RFC 1939 §5: NOOP does nothing; +OK
            case "NOOP" -> {
                if (state == State.TRANSACTION) {
                    send("+OK");
                } else {
                    send("-ERR command not valid in this state");
                }
            }
            // RFC 1939 §3: these commands exist, but only in the TRANSACTION state
            case "STAT", "LIST", "RETR", "DELE", "RSET", "TOP", "UIDL" ->
                    send("-ERR command not valid in this state");
            // RFC 1939 §9: a negative status indicator for anything else
            default -> send("-ERR unknown command");
        }
        return true;
    }

    /** CAPA (RFC 2449 §5); the tag lines are USER, UIDL, RESP-CODES and AUTH-RESP-CODE. */
    private void capa() throws IOException {
        sendMultiline("+OK Capability list follows",
                List.of("USER", "UIDL", "RESP-CODES", "AUTH-RESP-CODE"));
    }

    /** QUIT (RFC 1939 §6 in TRANSACTION, §4 in AUTHORIZATION); returns false: always ends. */
    private boolean quit() throws IOException {
        if (state == State.TRANSACTION) {
            state = State.UPDATE; // RFC 1939 §6: only QUIT enters the UPDATE state
            int failed = mailbox.commit(List.of());
            send(failed == 0 ? "+OK bye" : "-ERR some deleted messages not removed");
        } else {
            send("+OK bye");
        }
        return false;
    }

    /** USER (RFC 1939 §7). The reply never tells whether the name exists. */
    private void user(String arg) throws IOException {
        if (state != State.AUTHORIZATION) {
            send("-ERR already logged in");
            return;
        }
        pendingUser = arg.strip();
        send("+OK");
    }

    /** PASS (RFC 1939 §7); returns false when the connection should be closed. */
    private boolean pass(String password) throws IOException {
        if (state != State.AUTHORIZATION) {
            send("-ERR already logged in");
            return true;
        }
        if (pendingUser == null) {
            send("-ERR USER first");
            return true;
        }
        String login = pendingUser;
        pendingUser = null; // a failed PASS needs a new USER
        char[] secret = password.toCharArray();
        Optional<MailAddress> who;
        try {
            who = authenticator.authenticate(login, secret);
        } finally {
            Arrays.fill(secret, '\0');
        }
        if (who.isEmpty()) {
            return authFailed(login);
        }
        return openMailbox(who.get());
    }

    private boolean authFailed(String login) throws IOException {
        authFailures++;
        LOG.warning(() -> "[" + id + "] auth failed user=" + login);
        try {
            Thread.sleep(config.authFailureDelay());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        // RFC 3206: AUTH response code; RFC 1939 §7 -ERR
        send("-ERR [AUTH] Authentication failed");
        return authFailures < config.maxAuthFailures();
    }

    private boolean openMailbox(MailAddress user) throws IOException {
        Mailbox opened;
        try {
            opened = store.open(user);
        } catch (MailboxLockedException e) {
            // RFC 3206 §4: IN-USE; RFC 1939 §8: exclusive access to the mailbox
            send("-ERR [IN-USE] Mailbox is locked by another session");
            return true;
        } catch (MailStoreException e) {
            LOG.warning(() -> "[" + id + "] cannot open mailbox user=" + user + ": "
                    + e.getMessage());
            // RFC 3206 §4: SYS/TEMP
            send("-ERR [SYS/TEMP] cannot open mailbox");
            return true;
        }
        mailbox = opened;
        state = State.TRANSACTION; // RFC 1939 §3: successful login enters TRANSACTION
        List<MailboxMessage> messages = opened.messages();
        long total = messages.stream().mapToLong(MailboxMessage::size).sum();
        LOG.info(() -> "[" + id + "] login user=" + user + " messages=" + messages.size()
                + " size=" + total + " moved_to_cur=" + opened.movedToCur());
        // RFC 1939 §7: +OK with a maildrop summary
        send("+OK " + messages.size() + " messages");
        return true;
    }

    private void sendMultiline(String first, List<String> lines) throws IOException {
        StringBuilder sb = new StringBuilder(first).append("\r\n");
        for (String l : lines) {
            sb.append(l).append("\r\n");
        }
        sb.append(".\r\n"); // RFC 1939 §3: multi-line responses end with a lone "."
        write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        LOG.info(() -> "[" + id + "] > " + first);
    }

    /** Sends one reply line; after {@link #shutdown()} nothing more is written. */
    private void send(String line) throws IOException {
        write((line + "\r\n").getBytes(StandardCharsets.US_ASCII)); // RFC 1939 §3: CRLF ends lines
        LOG.info(() -> "[" + id + "] > " + line);
    }

    private void write(byte[] bytes) throws IOException {
        writeLock.lock();
        try {
            if (closed) {
                return;
            }
            OutputStream out = socket.getOutputStream();
            out.write(bytes);
            out.flush();
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Server shutdown: a temporary error to the client, then close. Safe to call from another
     * thread. A writer stuck on a client that never reads holds the lock, so wait only briefly
     * and then just close the socket; that unblocks the writer with an IOException.
     */
    @Override
    public void shutdown() {
        boolean locked = false;
        try {
            locked = writeLock.tryLock(LOCK_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            if (locked && !closed) {
                sendShutdownBounded();
            }
        } finally {
            closeSocket();
            if (locked) {
                writeLock.unlock();
            }
        }
    }

    /** Writes the shutdown reply; a client whose receive buffer is full gets its socket closed. */
    private void sendShutdownBounded() {
        Thread watchdog = Thread.ofVirtual().name("pop3-" + id + "-shutdown").start(() -> {
            try {
                Thread.sleep(SHUTDOWN_WRITE_MILLIS);
                closeSocket();
            } catch (InterruptedException e) {
                // the write finished in time
            }
        });
        try {
            // RFC 3206 §4: SYS/TEMP, a transient system condition
            OutputStream out = socket.getOutputStream();
            out.write("-ERR [SYS/TEMP] server shutting down\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException e) {
            LOG.log(Level.FINE, "[{0}] shutdown reply failed: {1}", new Object[] {id, e});
        } finally {
            watchdog.interrupt();
        }
    }

    private void closeSocket() {
        closed = true;
        try {
            socket.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "[{0}] close failed: {1}", new Object[] {id, e});
        }
    }

    /** The log never sees the password; control characters are escaped by the log formatter. */
    private static String logged(String command) {
        int space = command.indexOf(' ');
        String verb = space < 0 ? command : command.substring(0, space);
        return verb.equalsIgnoreCase("PASS") ? verb + " ****" : command;
    }

    private static String describePeer(Socket socket) {
        if (socket.getRemoteSocketAddress() instanceof InetSocketAddress a) {
            return "[" + a.getAddress().getHostAddress() + "]:" + a.getPort();
        }
        return String.valueOf(socket.getRemoteSocketAddress());
    }
}
