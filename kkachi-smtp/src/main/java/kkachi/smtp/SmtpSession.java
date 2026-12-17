package kkachi.smtp;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import kkachi.store.MailStore;

/** One SMTP conversation over one socket (spec sections 8.1 to 8.3). */
final class SmtpSession implements Runnable {

    private static final Logger LOG = Logger.getLogger("smtpd");

    private final Socket socket;
    private final String id;
    private final SmtpConfig config;
    // not used until MAIL / RCPT / DATA arrive in the next task
    private final RecipientPolicy policy;
    private final MailStore store;
    private final Consumer<SmtpSession> onFinished;
    private final String peer;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile boolean closed;
    private int commandCount;

    /** The accepted EHLO / HELO argument; later written into the Received header. */
    private String clientName;
    /** True when the greeting command was EHLO (ESMTP), false for HELO (SMTP). */
    private boolean extended;

    SmtpSession(Socket socket, String id, SmtpConfig config, RecipientPolicy policy,
            MailStore store, Consumer<SmtpSession> onFinished) {
        this.socket = socket;
        this.id = id;
        this.config = config;
        this.policy = policy;
        this.store = store;
        this.onFinished = onFinished;
        this.peer = describePeer(socket);
    }

    String id() {
        return id;
    }

    @Override
    public void run() {
        LOG.info(() -> "[" + id + "] connect from " + peer);
        try {
            socket.setSoTimeout((int) config.timeout().toMillis());
            CommandLineReader reader =
                    new CommandLineReader(new BufferedInputStream(socket.getInputStream()));
            // RFC 5321 §4.2, §3.1: 220 greeting on connect
            send(Reply.of(220, null, config.hostname() + " ESMTP Kkachi"));
            converse(reader);
        } catch (IOException e) {
            // client dropped or we were shut down: end quietly
        } finally {
            closeSocket();
            onFinished.accept(this);
            LOG.info(() -> "[" + id + "] disconnect from " + peer + " commands=" + commandCount);
        }
    }

    private void converse(CommandLineReader reader) throws IOException {
        while (true) {
            Optional<String> line;
            try {
                line = reader.readLine();
            } catch (LineTooLongException e) {
                // RFC 5321 §4.5.3.1.4, §4.2.4: command line too long; 500 5.5.2
                send(Reply.of(500, "5.5.2", "Line too long"));
                continue;
            } catch (SocketTimeoutException e) {
                // RFC 5321 §4.5.3.2: server timeout; 421 and close
                send(Reply.of(421, "4.4.2", config.hostname() + " Error: timeout exceeded"));
                return;
            }
            if (line.isEmpty()) {
                return; // EOF
            }
            commandCount++;
            String text = line.get();
            LOG.info(() -> "[" + id + "] < " + text);
            if (!dispatch(text)) {
                return;
            }
        }
    }

    /** Handles one command line; returns false when the session should end. */
    private boolean dispatch(String text) throws IOException {
        int space = text.indexOf(' ');
        String verb = (space < 0 ? text : text.substring(0, space)).toUpperCase(Locale.ROOT);
        String arg = space < 0 ? "" : text.substring(space + 1).trim();
        switch (verb) {
            case "EHLO", "HELO" -> send(greet(verb.equals("EHLO"), arg));
            // RFC 5321 §4.1.1.5: RSET aborts the transaction; 250
            case "RSET" -> send(Reply.of(250, "2.0.0", "Ok"));
            // RFC 5321 §4.1.1.9: NOOP does nothing; 250
            case "NOOP" -> send(Reply.of(250, "2.0.0", "Ok"));
            case "QUIT" -> {
                // RFC 5321 §4.1.1.10: 221 then close
                send(Reply.of(221, "2.0.0", "Bye"));
                return false;
            }
            // RFC 5321 §3.5.3: 252 lets us decline to reveal whether a user exists
            case "VRFY" -> send(Reply.of(252, "2.0.0", "Cannot VRFY user"));
            // RFC 5321 §4.1.1.8: HELP; 214 help message
            case "HELP" -> send(Reply.of(214, "2.0.0", "https://www.rfc-editor.org/rfc/rfc5321"));
            // RFC 5321 §4.2.4: 502 for recognized but unimplemented commands
            case "EXPN", "STARTTLS", "AUTH", "BDAT", "ETRN" -> send(notImplemented());
            // placeholder until MAIL / RCPT / DATA are implemented
            case "MAIL", "RCPT", "DATA" -> send(notImplemented());
            // RFC 5321 §4.2.4: 500 for unrecognized commands
            default -> send(Reply.of(500, "5.5.2", "Command unrecognized"));
        }
        return true;
    }

    private static Reply notImplemented() {
        // RFC 5321 §4.2.4: 502 command not implemented
        return Reply.of(502, "5.5.1", "Command not implemented");
    }

    /** EHLO / HELO (RFC 5321 §4.1.1.1). The argument ends up in a header, so it must be plain. */
    private Reply greet(boolean ehlo, String arg) {
        if (!isPlainArgument(arg)) {
            // RFC 5321 §4.1.1.1: argument required; §4.2.3 501 syntax error in parameters
            return Reply.of(501, "5.5.4", "Syntax: " + (ehlo ? "EHLO" : "HELO") + " hostname");
        }
        clientName = arg;
        extended = ehlo;
        if (!ehlo) {
            // RFC 5321 §4.1.1.1: HELO answers 250 with our name
            return Reply.of(250, null, config.hostname());
        }
        // RFC 5321 §4.1.1.1, §4.1.4; extensions: RFC 1870 SIZE, RFC 6152 8BITMIME,
        // RFC 2034 ENHANCEDSTATUSCODES; multi-line format per §4.2.1
        return Reply.multiline(250, List.of(
                config.hostname(),
                "SIZE " + config.messageSizeLimit(),
                "8BITMIME",
                "ENHANCEDSTATUSCODES"));
    }

    private static boolean isPlainArgument(String arg) {
        if (arg.isEmpty()) {
            return false;
        }
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    /** Sends a reply; after {@link #shutdown()} nothing more is written. */
    private void send(Reply reply) throws IOException {
        writeLock.lock();
        try {
            if (closed) {
                return;
            }
            OutputStream out = socket.getOutputStream();
            out.write(reply.bytes());
            out.flush();
        } finally {
            writeLock.unlock();
        }
        String first = reply.lines().getFirst();
        String enhanced = reply.enhanced() == null ? "" : reply.enhanced() + " ";
        LOG.info(() -> "[" + id + "] > " + reply.code() + " " + enhanced + first);
    }

    /**
     * Server shutdown: 421 to the client, then close. Safe to call from another thread.
     * A writer stuck on a client that never reads holds the lock, so wait only briefly and
     * then just close the socket; that unblocks the writer with an IOException.
     */
    void shutdown() {
        boolean locked = false;
        try {
            locked = writeLock.tryLock(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            if (locked && !closed) {
                try {
                    // RFC 5321 §3.8, §4.2.2: 421 service not available, closing channel
                    socket.getOutputStream()
                            .write(Reply.of(421, "4.3.2", "Service shutting down").bytes());
                    socket.getOutputStream().flush();
                } catch (IOException e) {
                    LOG.log(Level.FINE, "[{0}] shutdown reply failed: {1}", new Object[] {id, e});
                }
            }
        } finally {
            closeSocket();
            if (locked) {
                writeLock.unlock();
            }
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

    private static String describePeer(Socket socket) {
        if (socket.getRemoteSocketAddress() instanceof InetSocketAddress a) {
            return "[" + a.getAddress().getHostAddress() + "]:" + a.getPort();
        }
        return String.valueOf(socket.getRemoteSocketAddress());
    }
}
