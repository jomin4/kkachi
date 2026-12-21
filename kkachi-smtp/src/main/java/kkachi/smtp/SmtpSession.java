package kkachi.smtp;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.logging.Logger;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.common.QueueIds;
import kkachi.common.net.CommandLineReader;
import kkachi.common.net.LineTooLongException;
import kkachi.common.net.Session;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import kkachi.store.RecipientCopy;

/** One SMTP conversation over one socket (spec sections 8.1 to 8.3). */
final class SmtpSession implements Session {

    private static final Logger LOG = Logger.getLogger("smtpd");
    /** How long {@link #shutdown()} waits for a reply or delivery in progress to finish. */
    private static final long LOCK_WAIT_MILLIS = 1000;
    /** How long the 421 write in {@link #shutdown()} may block before the socket is closed. */
    private static final long SHUTDOWN_WRITE_MILLIS = 1000;
    /** RFC 5321 §4.5.3.1.4: command line is at most 512 octets including CRLF. */
    private static final int MAX_COMMAND_LINE = 512;
    /** RFC 4954 §4: AUTH command lines and AUTH exchange lines may be up to 12288 octets. */
    private static final int MAX_AUTH_LINE = 12288;
    /** Spec section 7.4: the third failed AUTH on one connection closes it. */
    private static final int MAX_AUTH_FAILURES = 3;
    /** RFC 4954 §4: the LOGIN mechanism's challenges, base64 of "Username:" and "Password:". */
    private static final String LOGIN_USERNAME = "VXNlcm5hbWU6";
    private static final String LOGIN_PASSWORD = "UGFzc3dvcmQ6";

    /** The accepted TCP connection; peer address and port always come from here. */
    private final Socket rawSocket;
    /**
     * The socket replies are written to: {@link #rawSocket} until STARTTLS succeeds, then the
     * TLS socket layered over it. Volatile because {@link #shutdown()} runs on another thread.
     */
    private volatile Socket socket;
    private final String id;
    private final SmtpConfig config;
    private final RecipientPolicy policy;
    private final MailStore store;
    /** Null on the MTA port; set on the submission port (spec section 7.1). */
    private final SubmissionConfig submission;
    private final Consumer<Session> onFinished;
    private final String peer;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile boolean closed;
    private final CountDownLatch finished = new CountDownLatch(1);
    private int commandCount;

    /** The accepted EHLO / HELO argument; later written into the Received header. */
    private String clientName;
    /** True when the greeting command was EHLO (ESMTP), false for HELO (SMTP). */
    private boolean extended;
    private final Transaction tx = new Transaction();
    /** True once STARTTLS has completed its handshake (RFC 3207 §4.2). */
    private boolean tls;
    /** Reads commands from {@link #socket}; replaced when STARTTLS succeeds. */
    private volatile CommandLineReader reader;
    /** The buffer under {@link #reader}, to count bytes pipelined after STARTTLS. */
    private CountingBufferedInputStream buffered;
    /** The address AUTH logged in as, or null before a successful AUTH (RFC 4954 §4). */
    private MailAddress authenticated;
    /** Failed AUTH attempts on this connection (spec section 7.4). */
    private int authFailures;

    /** An MTA-port session (no STARTTLS, no AUTH). */
    SmtpSession(Socket socket, String id, SmtpConfig config, RecipientPolicy policy,
            MailStore store, Consumer<Session> onFinished) {
        this(socket, id, config, policy, store, null, onFinished);
    }

    /** @param submission null for the MTA port, or the submission settings (spec section 7.1) */
    SmtpSession(Socket socket, String id, SmtpConfig config, RecipientPolicy policy,
            MailStore store, SubmissionConfig submission, Consumer<Session> onFinished) {
        this.rawSocket = socket;
        this.socket = socket;
        this.id = id;
        this.config = config;
        this.policy = policy;
        this.store = store;
        this.submission = submission;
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
            rawSocket.setSoTimeout((int) config.timeout().toMillis());
            openReader(rawSocket);
            // RFC 5321 §4.2, §3.1: 220 greeting on connect
            send(Reply.of(220, null, config.hostname() + " ESMTP Kkachi"));
            converse();
        } catch (IOException e) {
            // client dropped or we were shut down: end quietly
        } finally {
            closeSocket(true); // the session's own thread: no write can be in progress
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

    /** Builds the command reader over the given socket's input. */
    private void openReader(Socket over) throws IOException {
        buffered = new CountingBufferedInputStream(over.getInputStream());
        // The MTA port keeps the v0.3 limit. The submission port reads up to the AUTH limit and
        // checks the length of other commands after seeing the verb (RFC 4954 §4).
        reader = new CommandLineReader(buffered, submission == null ? MAX_COMMAND_LINE : MAX_AUTH_LINE);
    }

    private void converse() throws IOException {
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
            String text = line.get();
            if (submission != null && !verbOf(text).equals("AUTH")
                    && text.length() > MAX_COMMAND_LINE - 2) {
                // RFC 5321 §4.5.3.1.4, §4.2.4: only AUTH may be longer (RFC 4954 §4); 500 5.5.2
                send(Reply.of(500, "5.5.2", "Line too long"));
                continue;
            }
            commandCount++;
            LOG.info(() -> "[" + id + "] < " + escapeControls(logged(text)));
            if (!dispatch(text)) {
                return;
            }
        }
    }

    /** Handles one command line; returns false when the session should end. */
    private boolean dispatch(String text) throws IOException {
        int space = text.indexOf(' ');
        String verb = verbOf(text);
        String arg = space < 0 ? "" : text.substring(space + 1).trim();
        switch (verb) {
            case "EHLO", "HELO" -> send(greet(verb.equals("EHLO"), arg));
            // RFC 5321 §4.1.1.5: RSET aborts the transaction; 250
            case "RSET" -> {
                tx.reset();
                send(Reply.of(250, "2.0.0", "Ok"));
            }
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
            case "STARTTLS" -> {
                return startTls(arg);
            }
            case "AUTH" -> {
                return auth(arg);
            }
            // RFC 5321 §4.2.4: 502 for recognized but unimplemented commands
            case "EXPN", "BDAT", "ETRN" -> send(notImplemented());
            case "MAIL" -> send(mail(arg));
            case "RCPT" -> send(rcpt(arg));
            case "DATA" -> {
                return data();
            }
            // RFC 5321 §4.2.4: 500 for unrecognized commands
            default -> send(Reply.of(500, "5.5.2", "Command unrecognized"));
        }
        return true;
    }

    /**
     * STARTTLS (RFC 3207; spec section 7.3); returns false when the session should end.
     * The checks follow the order of the spec table.
     */
    private boolean startTls(String arg) throws IOException {
        if (submission == null) {
            // spec section 7.6: the MTA port answers exactly as in v0.3
            send(notImplemented());
            return true;
        }
        if (clientName == null || !extended) {
            // RFC 3207 §4: STARTTLS is an ESMTP extension, so it needs EHLO; RFC 5321 §4.2.4 503
            send(outOfSequence("need EHLO first"));
            return true;
        }
        if (!arg.isEmpty()) {
            // RFC 3207 §4: STARTTLS takes no parameters; 501 syntax error
            send(Reply.of(501, "5.5.4", "Syntax: STARTTLS"));
            return true;
        }
        if (tls) {
            // RFC 3207 §4.2: STARTTLS is not offered again once TLS is active; 503
            send(outOfSequence("TLS already active"));
            return true;
        }
        // Hold the write lock through the handshake: a shutdown meanwhile cannot write a 421
        // into the handshake; it waits briefly, then closes the raw socket, which ends it.
        writeLock.lock();
        try {
            // RFC 3207 §4: 220 Ready to start TLS
            send(Reply.of(220, "2.0.0", "Ready to start TLS"));
            if (closed) {
                return false;
            }
            // RFC 3207 §6: whatever the client sent after STARTTLS was sent in plain text before
            // TLS; it must not be read as if it came over TLS (command injection), so drop it.
            int pending = buffered.buffered();
            if (pending > 0) {
                LOG.warning(() -> "[" + id + "] discarded " + pending + " bytes sent before TLS");
            }
            SSLSocket tlsSocket;
            try {
                tlsSocket = (SSLSocket) submission.tls().getSocketFactory().createSocket(
                        rawSocket, rawSocket.getInetAddress().getHostAddress(), rawSocket.getPort(), true);
                tlsSocket.setUseClientMode(false);
                // RFC 8996, RFC 8314 §4.1: TLS 1.2 or later only
                tlsSocket.setEnabledProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
                // spec section 6.4: the handshake must also finish within smtpd_timeout
                tlsSocket.setSoTimeout((int) config.timeout().toMillis());
                tlsSocket.startHandshake();
            } catch (IOException e) {
                // spec section 6.4: no plain-text reply can be sent on a broken TLS start; close
                LOG.info(() -> "[" + id + "] tls handshake failed: " + e.getMessage());
                return false;
            }
            socket = tlsSocket;
            openReader(tlsSocket);
        } finally {
            writeLock.unlock();
        }
        // RFC 3207 §4.2: forget everything learned before TLS, including any authentication;
        // the client starts again with EHLO
        tls = true;
        clientName = null;
        extended = false;
        tx.reset();
        authenticated = null;
        authFailures = 0;
        SSLSession session = ((SSLSocket) socket).getSession();
        LOG.info(() -> "[" + id + "] tls established: " + session.getProtocol() + " "
                + session.getCipherSuite());
        return true;
    }

    /**
     * AUTH (RFC 4954; spec section 7.4); returns false when the session should end.
     * The checks follow the order of the spec table, except that a transaction in progress is
     * checked before "already authenticated" so that its own reply can be seen.
     */
    private boolean auth(String arg) throws IOException {
        if (submission == null) {
            // spec section 7.6: the MTA port answers exactly as in v0.3
            send(notImplemented());
            return true;
        }
        if (clientName == null || !extended) {
            // RFC 4954 §4: AUTH is an ESMTP extension, so it needs EHLO; RFC 5321 §4.2.4 503
            send(outOfSequence("need EHLO first"));
            return true;
        }
        if (!tls) {
            // RFC 4954 §6, RFC 8314 §4.1: no AUTH over plain text; 538
            send(Reply.of(538, "5.7.11", "Encryption required for requested authentication mechanism"));
            return true;
        }
        if (tx.isOpen()) {
            // RFC 4954 §4: AUTH is not permitted during a mail transaction; 503
            send(outOfSequence("AUTH not allowed during a mail transaction"));
            return true;
        }
        if (authenticated != null) {
            // RFC 4954 §4: after a successful AUTH, no more AUTH commands; 503
            send(outOfSequence("already authenticated"));
            return true;
        }
        int space = arg.indexOf(' ');
        String mechanism = (space < 0 ? arg : arg.substring(0, space)).toUpperCase(Locale.ROOT);
        String initial = space < 0 ? null : arg.substring(space + 1).trim();
        try {
            return switch (mechanism) {
                case "PLAIN" -> authPlain(initial);
                case "LOGIN" -> authLogin(initial);
                default -> {
                    // RFC 4954 §4: 504 unrecognized authentication mechanism
                    send(Reply.of(504, "5.5.4", "Unrecognized authentication type"));
                    yield true;
                }
            };
        } catch (AuthAborted e) {
            return !e.endSession;
        }
    }

    /** PLAIN (RFC 4616): one response {@code authzid NUL authcid NUL passwd}. */
    private boolean authPlain(String initial) throws IOException, AuthAborted {
        // RFC 4954 §4: without an initial response the server sends an empty challenge
        byte[] message = response(initial, "");
        Optional<SaslPlain> parsed = SaslPlain.parse(message);
        Arrays.fill(message, (byte) 0);
        if (parsed.isEmpty()) {
            return authFailed("PLAIN");
        }
        SaslPlain plain = parsed.get();
        try {
            Optional<MailAddress> user =
                    submission.authenticator().authenticate(plain.authcid(), plain.password());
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
    private boolean authLogin(String initial) throws IOException, AuthAborted {
        byte[] name = response(initial, LOGIN_USERNAME);
        byte[] secret = response(null, LOGIN_PASSWORD);
        char[] password = null;
        try {
            String login = SaslPlain.decode(name, 0, name.length).toString();
            CharBuffer chars = SaslPlain.decode(secret, 0, secret.length);
            password = new char[chars.remaining()];
            chars.get(password);
            Arrays.fill(chars.array(), '\0');
            Optional<MailAddress> user = submission.authenticator().authenticate(login, password);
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
            send(Reply.of(334, null, challenge));
            Optional<String> line;
            try {
                line = reader.readLine();
            } catch (LineTooLongException e) {
                // RFC 4954 §4: exchange line over 12288 octets; 500 5.5.6 and the AUTH ends
                send(Reply.of(500, "5.5.6", "Authentication Exchange line is too long"));
                throw new AuthAborted(false);
            } catch (SocketTimeoutException e) {
                // RFC 5321 §4.5.3.2: server timeout; 421 and close
                send(Reply.of(421, "4.4.2", config.hostname() + " Error: timeout exceeded"));
                throw new AuthAborted(true);
            }
            if (line.isEmpty()) {
                throw new AuthAborted(true); // EOF
            }
            text = line.get();
            LOG.info(() -> "[" + id + "] < ***");
            if (text.equals("*")) {
                // RFC 4954 §4: "*" cancels the exchange; 501
                send(Reply.of(501, "5.0.0", "Authentication cancelled"));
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
            send(Reply.of(501, "5.5.2", "Cannot decode response"));
            throw new AuthAborted(false);
        }
    }

    private boolean authSucceeded(String mechanism, MailAddress user) throws IOException {
        authenticated = user;
        LOG.info(() -> "[" + id + "] auth ok: method=" + mechanism + ", user=" + user);
        // RFC 4954 §6: 235 authentication succeeded
        send(Reply.of(235, "2.7.0", "Authentication successful"));
        return true;
    }

    /** A failed AUTH: wait, then 535; the third failure closes the connection instead. */
    private boolean authFailed(String mechanism) throws IOException {
        authFailures++;
        // spec section 8: the login name is not logged (it may be a mistyped password)
        LOG.warning(() -> "[" + id + "] auth failed: method=" + mechanism + " from " + clientIp());
        try {
            Thread.sleep(submission.authFailureDelay());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (authFailures >= MAX_AUTH_FAILURES) {
            // RFC 5321 §3.8: 421 and close; spec section 7.4: too many failures
            send(Reply.of(421, "4.7.0", "Error: too many authentication failures"));
            return false;
        }
        // RFC 4954 §6: 535 authentication credentials invalid (the reason is not told)
        send(Reply.of(535, "5.7.8", "Authentication credentials invalid"));
        return true;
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

    private static Reply notImplemented() {
        // RFC 5321 §4.2.4: 502 command not implemented
        return Reply.of(502, "5.5.1", "Command not implemented");
    }

    private static Reply outOfSequence(String what) {
        // RFC 5321 §4.2.4, §4.1.4: 503 bad sequence of commands
        return Reply.of(503, "5.5.1", "Error: " + what);
    }

    /** MAIL FROM (RFC 5321 §4.1.1.2, RFC 1870). */
    private Reply mail(String arg) {
        if (clientName == null) {
            return outOfSequence("need EHLO/HELO first");
        }
        if (tx.isOpen()) {
            return outOfSequence("nested MAIL command");
        }
        MailFromArgs args;
        try {
            args = PathParser.parseMailFrom(arg);
        } catch (PathSyntaxException e) {
            if (e.kind() == PathSyntaxException.Kind.UNKNOWN_PARAMETER) {
                // RFC 5321 §4.2.2: 555 parameter not recognized
                return Reply.of(555, "5.5.4", "Unsupported option");
            }
            // RFC 5321 §4.2.3: 501 syntax error in parameters
            return Reply.of(501, "5.1.7", "Bad sender address syntax");
        }
        if (args.size().isPresent() && args.size().getAsLong() > config.messageSizeLimit()) {
            // RFC 1870 §6: 552 declared size exceeds the fixed maximum
            return Reply.of(552, "5.3.4", "Message size exceeds fixed limit");
        }
        if (submission != null) {
            Reply refused = checkSender(args.reversePath());
            if (refused != null) {
                return refused;
            }
        }
        tx.begin(args.reversePath(), args.body());
        // RFC 5321 §4.1.1.2: 250 OK
        return Reply.of(250, "2.1.0", "Ok");
    }

    /**
     * Submission port sender rules (v0.4 spec 7.5): log in first, then send only as yourself.
     * Returns null when the sender is allowed.
     */
    private Reply checkSender(String reversePath) {
        if (authenticated == null) {
            // RFC 4954 §6, RFC 6409 §4.3: 530 authentication required (mynetworks is not consulted)
            return Reply.of(530, "5.7.0", "Authentication required");
        }
        if (reversePath.isEmpty()) {
            return null; // RFC 5321 §4.5.5: the null sender is allowed (bounces, auto-replies)
        }
        boolean owned;
        try {
            owned = MailAddress.parse(reversePath).key().equals(authenticated.key());
        } catch (AddressSyntaxException e) {
            owned = false; // defensive: PathParser accepted it; if parsing fails, fail closed (not owned)
        }
        if (!owned) {
            // RFC 5321 §4.2.2: 553 mailbox name not allowed (Postfix reject_sender_login_mismatch wording)
            return Reply.of(553, "5.7.1", "<" + reversePath + ">: Sender address rejected: not owned by user");
        }
        return null;
    }

    /** RCPT TO (RFC 5321 §4.1.1.3); the policy decides acceptance (spec section 8.4). */
    private Reply rcpt(String arg) {
        if (clientName == null) {
            return outOfSequence("need EHLO/HELO first");
        }
        if (!tx.isOpen()) {
            return outOfSequence("need MAIL command");
        }
        MailAddress rcpt;
        try {
            rcpt = PathParser.parseRcptTo(arg, config.defaultDomain());
        } catch (PathSyntaxException e) {
            if (e.kind() == PathSyntaxException.Kind.UNKNOWN_PARAMETER) {
                // RFC 5321 §4.2.2: 555 parameter not recognized
                return Reply.of(555, "5.5.4", "Unsupported option");
            }
            // RFC 5321 §4.2.3: 501 syntax error in parameters
            return Reply.of(501, "5.1.3", "Bad recipient address syntax");
        }
        Reply reply = policy.check(rcpt, tx.acceptedCount(), clientAddress(), authenticated != null);
        if (reply.code() == 250) {
            tx.addRecipient(rcpt);
        } else {
            LOG.warning(() -> "[" + id + "] reject RCPT <" + rcpt.localPart() + "@" + rcpt.domain()
                    + ">: " + reply.code() + " " + reply.enhanced() + " " + reply.lines().getFirst());
        }
        return reply;
    }

    /** DATA (RFC 5321 §4.1.1.4); returns false when the session should end. */
    private boolean data() throws IOException {
        if (clientName == null) {
            send(outOfSequence("need EHLO/HELO first"));
            return true;
        }
        if (!tx.isOpen()) {
            send(outOfSequence("need MAIL command"));
            return true;
        }
        if (tx.acceptedCount() == 0) {
            send(outOfSequence("need RCPT command"));
            return true;
        }
        String queueId = QueueIds.next();
        // RFC 5321 §4.1.1.4: 354 start mail input
        send(Reply.of(354, null, "End data with <CR><LF>.<CR><LF>"));
        DataResult body;
        try {
            body = DataReader.read(reader.getStream(), config.messageSizeLimit());
        } catch (SocketTimeoutException e) {
            // RFC 5321 §4.5.3.2: server timeout; 421 and close
            send(Reply.of(421, "4.4.2", config.hostname() + " Error: timeout exceeded"));
            return false;
        }
        // Hold the write lock from the end of DATA until the reply is sent, so that a shutdown
        // waits for the delivery and its 421 can only follow the reply, never replace it.
        writeLock.lock();
        try {
            if (closed) {
                // Shut down before the message was taken: the client got no reply and will retry,
                // so storing it now would only create a duplicate.
                return false;
            }
            send(finish(body, queueId));
        } finally {
            writeLock.unlock();
        }
        tx.reset(); // RFC 5321 §4.1.1.4: the transaction ends with the reply
        return true;
    }

    private Reply finish(DataResult body, String queueId) {
        if (body.bareCrOrLf()) {
            // RFC 5321 §2.3.8: bare CR / LF are not allowed; 550 permanent failure
            return Reply.of(550, "5.6.0", "Message contains bare CR or LF");
        }
        if (body.tooLarge()) {
            // RFC 1870 §6: 552 message size exceeds fixed maximum
            return Reply.of(552, "5.3.4", "Message size exceeds fixed limit");
        }
        String ip = clientIp();
        ZonedDateTime now = ZonedDateTime.now();
        // RFC 3848: ESMTP / ESMTPS / ESMTPSA / SMTP; the login name is not written (spec 7.7)
        String with = ReceivedHeader.withKeyword(extended, tls, authenticated != null);
        List<RecipientCopy> copies = new ArrayList<>();
        for (MailAddress rcpt : tx.recipients()) {
            String header = ReceivedHeader.build(clientName, ip, config.hostname(), with,
                    queueId, rcpt, now);
            copies.add(new RecipientCopy(rcpt, header.getBytes(StandardCharsets.US_ASCII)));
        }
        try {
            // RFC 5321 §4.4: one Received header without "for" is shared by relayed recipients
            byte[] shared = ReceivedHeader.build(clientName, ip, config.hostname(), with,
                    queueId, null, now).getBytes(StandardCharsets.US_ASCII);
            store.deliver(new Delivery(tx.reversePath(), copies, body.content(), id,
                    queueId, shared, tx.bodyType()));
        } catch (MailStoreException e) {
            LOG.warning(() -> "[" + id + "] delivery failed: " + e.getMessage());
            for (Throwable suppressed : e.getSuppressed()) {
                LOG.warning(() -> "[" + id + "] delivery failed: " + suppressed.getMessage());
            }
            // RFC 5321 §4.2.1, §4.5.4.1: 451 local error in processing, client retries later
            return Reply.of(451, "4.3.0", "Error: queue file write error");
        }
        // RFC 5321 §4.1.1.4: 250 after the message is accepted
        return Reply.of(250, "2.0.0", "Ok: queued as " + queueId);
    }

    /** The peer IP address as text, or {@code unknown}. */
    private String clientIp() {
        return rawSocket.getRemoteSocketAddress() instanceof InetSocketAddress a
                ? a.getAddress().getHostAddress() : "unknown";
    }

    /** The peer address, or null when the socket has no IP address; null is never trusted. */
    private InetAddress clientAddress() {
        return rawSocket.getRemoteSocketAddress() instanceof InetSocketAddress a ? a.getAddress() : null;
    }

    /** EHLO / HELO (RFC 5321 §4.1.1.1). The argument ends up in a header, so it must be plain. */
    private Reply greet(boolean ehlo, String arg) {
        if (!isPlainArgument(arg)) {
            // RFC 5321 §4.1.1.1: argument required; §4.2.3 501 syntax error in parameters
            return Reply.of(501, "5.5.4", "Syntax: " + (ehlo ? "EHLO" : "HELO") + " hostname");
        }
        clientName = arg;
        extended = ehlo;
        tx.reset(); // RFC 5321 §4.1.4: EHLO / HELO clears the transaction
        if (!ehlo) {
            // RFC 5321 §4.1.1.1: HELO answers 250 with our name
            return Reply.of(250, null, config.hostname());
        }
        // RFC 5321 §4.1.1.1, §4.1.4; extensions: RFC 1870 SIZE, RFC 6152 8BITMIME,
        // RFC 2034 ENHANCEDSTATUSCODES; multi-line format per §4.2.1
        List<String> lines = new ArrayList<>(List.of(
                config.hostname(),
                "SIZE " + config.messageSizeLimit(),
                "8BITMIME"));
        // Submission keywords go before ENHANCEDSTATUSCODES, as in Postfix, so the MTA port's
        // last line stays the same as in v0.3.
        if (submission != null) {
            if (tls) {
                // RFC 4954 §3: AUTH and its mechanisms; RFC 8314 §4.1: offered only over TLS.
                // RFC 3207 §4.2: STARTTLS is not offered after TLS.
                lines.add("AUTH PLAIN LOGIN");
            } else {
                // RFC 3207 §4: STARTTLS keyword; RFC 4954 §4: AUTH may be hidden before TLS
                lines.add("STARTTLS");
            }
        }
        lines.add("ENHANCEDSTATUSCODES");
        return Reply.multiline(250, lines);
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
     * The session holds the lock while it delivers a message and sends the reply, so the 421
     * comes after that reply. A writer stuck on a client that never reads also holds the lock,
     * so wait only briefly and then just close the socket; that unblocks the writer with an
     * IOException. A delivery in progress is file I/O only and still completes.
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
                send421Bounded();
            }
        } finally {
            // Without the lock a writer may be stuck holding the TLS record lock: abort instead
            closeSocket(locked);
            if (locked) {
                writeLock.unlock();
            }
        }
    }

    /** Writes the 421; a client whose receive buffer is full gets its socket closed instead. */
    private void send421Bounded() {
        Thread watchdog = Thread.ofVirtual().name("smtp-" + id + "-shutdown").start(() -> {
            try {
                Thread.sleep(SHUTDOWN_WRITE_MILLIS);
                closeSocket(false); // the 421 write is stuck holding the TLS record lock
            } catch (InterruptedException e) {
                // the write finished in time
            }
        });
        try {
            // RFC 5321 §3.8, §4.2.2: 421 service not available, closing channel
            OutputStream out = socket.getOutputStream();
            out.write(Reply.of(421, "4.3.2", "Service shutting down").bytes());
            out.flush();
        } catch (IOException e) {
            LOG.log(Level.FINE, "[{0}] shutdown reply failed: {1}", new Object[] {id, e});
        } finally {
            watchdog.interrupt();
        }
    }

    /**
     * Closes the connection. {@code graceful} closes the TLS socket first, which sends
     * close_notify (RFC 8446 §6.1) and then closes the raw socket; only safe when no other
     * thread can be blocked writing. The JDK's TLS close waits, without a timeout, for the
     * record lock that a blocked write holds, so from another thread ({@code graceful} false)
     * the raw socket is closed first: that aborts the TLS connection without close_notify and
     * unblocks the writer with an IOException.
     */
    private void closeSocket(boolean graceful) {
        closed = true;
        Socket current = socket;
        if (graceful) {
            close(current);
            if (current != rawSocket) {
                close(rawSocket);
            }
        } else {
            close(rawSocket);
            if (current != rawSocket) {
                close(current);
            }
        }
    }

    private void close(Socket s) {
        try {
            s.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "[{0}] close failed: {1}", new Object[] {id, e});
        }
    }

    /** A {@link BufferedInputStream} that tells how many bytes it holds but has not handed out. */
    private static final class CountingBufferedInputStream extends BufferedInputStream {
        CountingBufferedInputStream(InputStream in) {
            super(in);
        }

        /**
         * Bytes already read from the socket and still in the buffer. Unlike {@link #available()}
         * this leaves out bytes still waiting in the socket, such as a TLS ClientHello sent
         * after our 220.
         */
        synchronized int buffered() {
            return count - pos;
        }
    }

    /** The command verb of a line, upper-cased. */
    private static String verbOf(String text) {
        int space = text.indexOf(' ');
        return (space < 0 ? text : text.substring(0, space)).toUpperCase(Locale.ROOT);
    }

    /** The command verbs {@link #dispatch(String)} knows. */
    private static final Set<String> KNOWN_VERBS = Set.of("EHLO", "HELO", "RSET", "NOOP", "QUIT",
            "VRFY", "HELP", "STARTTLS", "AUTH", "EXPN", "BDAT", "ETRN", "MAIL", "RCPT", "DATA");

    /**
     * A command line as it is logged. AUTH lines are masked ({@link #maskAuth(String)}). On the
     * submission port any other line with an unknown verb is logged as {@code ***}: when an AUTH
     * exchange ends early (501 or 500 5.5.6, RFC 4954 §4), a pipelined exchange line is read as
     * a command, and it may be a base64 password (spec section 8). The MTA port logs as in v0.3.
     */
    private String logged(String text) {
        if (AUTH_LINE.matcher(text).matches()) {
            return maskAuth(text);
        }
        if (submission != null && !KNOWN_VERBS.contains(verbOf(text))) {
            return "***";
        }
        return text;
    }

    /**
     * Spec section 8: an AUTH line is logged as {@code AUTH <MECH> ***}, or {@code AUTH <MECH>}
     * without an initial response, so that credentials never reach the log.
     */
    private static String maskAuth(String text) {
        // Also malformed lines (leading blanks, tabs or other control chars as separators):
        // anything that starts with AUTH is masked, whatever the dispatcher makes of it.
        Matcher auth = AUTH_LINE.matcher(text);
        if (!auth.matches()) {
            return text;
        }
        String rest = auth.group(1);
        if (rest.isBlank()) {
            return "AUTH";
        }
        // Only the mechanisms we offer (RFC 4954 §3: PLAIN, LOGIN) are shown; any other token may
        // be a credential sent in the mechanism's place, so it is never logged
        Matcher mech = AUTH_MECHANISM.matcher(rest);
        if (!mech.matches()) {
            return "AUTH ***";
        }
        String masked = "AUTH " + mech.group(1).toUpperCase(Locale.ROOT);
        return mech.group(2).isBlank() ? masked : masked + " ***";
    }

    /** A line starting with AUTH (any case, even glued on), after any blanks or control chars. */
    private static final Pattern AUTH_LINE =
            Pattern.compile("(?is)[\\s\\x00-\\x1f]*AUTH(.*)");
    /** PLAIN or LOGIN after AUTH, then whatever follows it (after a blank or control char). */
    private static final Pattern AUTH_MECHANISM =
            Pattern.compile("(?is)[\\s\\x00-\\x1f]+(PLAIN|LOGIN)((?:[\\s\\x00-\\x1f].*)?)");

    /** Client text goes to the log: escape control chars (CR, ESC, ...) as {@code \xNN}. */
    private static String escapeControls(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                sb.append(String.format("\\x%02x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String describePeer(Socket socket) {
        if (socket.getRemoteSocketAddress() instanceof InetSocketAddress a) {
            return "[" + a.getAddress().getHostAddress() + "]:" + a.getPort();
        }
        return String.valueOf(socket.getRemoteSocketAddress());
    }
}
