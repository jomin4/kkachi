import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.UUID;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Raw-socket SMTP / POP3 client for the Docker two-domain test (spec 11.2).
 *
 * <p>Single-file program: {@code java Scenario.java <command> ...}. It runs in the tester container on the
 * internal Docker network and never talks to the internet. No mail library is used on purpose.
 *
 * <pre>
 * send        &lt;from&gt; &lt;to&gt; &lt;host[:port]&gt; [text]          port defaults to 25
 * expect-retr &lt;host[:port]&gt; &lt;user&gt; &lt;password&gt; &lt;text&gt; &lt;timeoutSec&gt;   port defaults to 110
 * submit      &lt;host&gt; &lt;port&gt; &lt;user&gt; &lt;password&gt; &lt;from&gt; &lt;to&gt; &lt;text&gt;
 * expect-auth-required &lt;host&gt; &lt;port&gt;
 * </pre>
 *
 * <p>{@code send} puts {@code text} (a fresh token when omitted) in the Subject and body and prints it.
 * {@code expect-retr} logs in over POP3 until some message contains {@code text} or the time runs out.
 * {@code submit} talks to a submission port: STARTTLS, AUTH PLAIN, then sends {@code text} like {@code send}.
 * {@code expect-auth-required} sends EHLO and MAIL without TLS or AUTH and expects {@code 530}.
 * Exit code 0 on success, 1 on failure, 2 on bad usage.
 *
 * <p>The plaintext test passwords live only in test code and the README; the users files hold hashes.
 */
public final class Scenario {

    private static final String CRLF = "\r\n";
    private static final Duration CONNECT_RETRY = Duration.ofSeconds(30);
    private static final int SOCKET_TIMEOUT_MILLIS = 30_000;

    public static void main(String[] args) throws Exception {
        int code;
        try {
            code = run(args);
        } catch (ScenarioFailure e) {
            System.err.println("FAIL: " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }

    private static int run(String[] args) throws Exception {
        if (args.length >= 4 && args.length <= 5 && args[0].equals("send")) {
            String text = args.length == 5 ? args[4] : "kkachi-" + UUID.randomUUID();
            send(args[1], args[2], hostPort(args[3], 25), text);
            System.out.println("sent " + text);
            return 0;
        }
        if (args.length == 6 && args[0].equals("expect-retr")) {
            long timeout = Long.parseLong(args[5]);
            expectRetr(hostPort(args[1], 110), args[2], args[3], args[4], Duration.ofSeconds(timeout));
            System.out.println("found " + args[4]);
            return 0;
        }
        if (args.length == 8 && args[0].equals("submit")) {
            InetSocketAddress server = InetSocketAddress.createUnresolved(args[1], Integer.parseInt(args[2]));
            submit(server, args[3], args[4], args[5], args[6], args[7]);
            System.out.println("submitted " + args[7]);
            return 0;
        }
        if (args.length == 3 && args[0].equals("expect-auth-required")) {
            expectAuthRequired(InetSocketAddress.createUnresolved(args[1], Integer.parseInt(args[2])));
            System.out.println("MAIL before AUTH refused with 530");
            return 0;
        }
        System.err.println("usage: java Scenario.java send <from> <to> <host[:port]> [text]");
        System.err.println("       java Scenario.java expect-retr <host[:port]> <user> <password> <text> <timeoutSec>");
        System.err.println("       java Scenario.java submit <host> <port> <user> <password> <from> <to> <text>");
        System.err.println("       java Scenario.java expect-auth-required <host> <port>");
        return 2;
    }

    // ---- SMTP (RFC 5321) ----

    private static void send(String from, String to, InetSocketAddress server, String text) throws Exception {
        try (Socket socket = connectWithRetry(server)) {
            Wire wire = new Wire(socket);
            wire.expectSmtp(220);                               // RFC 5321 §4.2 greeting
            wire.smtp("EHLO tester.test", 250);                 // RFC 5321 §4.1.1.1
            transaction(wire, from, to, text);
        }
    }

    /** MAIL, RCPT, DATA with a small message carrying {@code text}, then QUIT. */
    private static void transaction(Wire wire, String from, String to, String text) throws IOException {
        wire.smtp("MAIL FROM:<" + from + ">", 250);         // RFC 5321 §4.1.1.2
        wire.smtp("RCPT TO:<" + to + ">", 250);             // RFC 5321 §4.1.1.3
        wire.smtp("DATA", 354);                             // RFC 5321 §4.1.1.4
        String message = "From: <" + from + ">" + CRLF
                + "To: <" + to + ">" + CRLF
                + "Subject: " + text + CRLF
                + "Date: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now()) + CRLF
                + "Message-ID: <" + UUID.randomUUID() + "@tester.test>" + CRLF
                + CRLF
                + "Docker two-domain test: " + text + CRLF
                + "." + CRLF;                               // RFC 5321 §4.1.1.4 end of data
        wire.write(message);
        wire.expectSmtp(250);
        wire.smtp("QUIT", 221);                             // RFC 5321 §4.1.1.10
    }

    // ---- submission (RFC 6409, RFC 3207 STARTTLS, RFC 4954 AUTH, RFC 4616 PLAIN) ----

    private static void submit(InetSocketAddress server, String user, String password, String from, String to,
            String text) throws Exception {
        try (Socket plain = connectWithRetry(server)) {
            Wire wire = new Wire(plain);
            wire.expectSmtp(220);                               // RFC 5321 §4.2 greeting
            wire.smtp("EHLO tester.test", 250);
            wire.smtp("STARTTLS", 220);                         // RFC 3207 §4: 220 Ready to start TLS
            try (SSLSocket tls = startTls(plain, server)) {
                Wire secure = new Wire(tls);
                // RFC 3207 §4.2: everything from before TLS is forgotten, so EHLO again.
                secure.smtp("EHLO tester.test", 250);
                // RFC 4616 §2: message = [authzid] NUL authcid NUL passwd, UTF-8; RFC 4954 §4 initial response.
                String plainResponse = Base64.getEncoder().encodeToString(
                        ("\0" + user + "\0" + password).getBytes(StandardCharsets.UTF_8));
                secure.smtp("AUTH PLAIN " + plainResponse, 235, "AUTH PLAIN ****"); // RFC 4954 §6: 235 success
                transaction(secure, from, to, text);
            }
        }
    }

    private static void expectAuthRequired(InetSocketAddress server) throws Exception {
        try (Socket socket = connectWithRetry(server)) {
            Wire wire = new Wire(socket);
            wire.expectSmtp(220);
            wire.smtp("EHLO tester.test", 250);
            // RFC 4954 §6: 530 5.7.0 Authentication required (no TLS, no AUTH on the submission port).
            wire.smtp("MAIL FROM:<tester@tester.test>", 530);
            wire.smtp("QUIT", 221);
        }
    }

    /**
     * Wraps the connected socket in TLS (RFC 3207 §4: the handshake starts right after the 220).
     *
     * <p>DOCKER TEST ONLY: this trusts every certificate, because the servers use a self-signed keystore made
     * by keytool when the image is built. A real client must never do this; it would accept any impostor.
     */
    private static SSLSocket startTls(Socket plain, InetSocketAddress server) throws Exception {
        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
                // Docker test only: trust everything.
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
                // Docker test only: trust everything.
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {trustAll}, null);
        SSLSocket tls = (SSLSocket) context.getSocketFactory()
                .createSocket(plain, server.getHostString(), server.getPort(), true);
        tls.setEnabledProtocols(new String[] {"TLSv1.3", "TLSv1.2"}); // RFC 8996, RFC 8314 §4.1
        tls.setUseClientMode(true);
        tls.startHandshake();
        return tls;
    }

    // ---- POP3 (RFC 1939) ----

    private static void expectRetr(InetSocketAddress server, String user, String password, String text,
            Duration timeout) throws Exception {
        Instant deadline = Instant.now().plus(timeout);
        String last = "no attempt";
        while (true) {
            try {
                if (mailboxContains(server, user, password, text)) {
                    return;
                }
                last = "no message contains the text yet";
            } catch (IOException | ScenarioFailure e) {
                last = e.getMessage();
            }
            if (Instant.now().isAfter(deadline)) {
                throw new ScenarioFailure("\"" + text + "\" not in " + user + "'s mailbox after "
                        + timeout.toSeconds() + "s (" + last + ")");
            }
            Thread.sleep(1000);
        }
    }

    private static boolean mailboxContains(InetSocketAddress server, String user, String password, String text)
            throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(server.getHostString(), server.getPort()), SOCKET_TIMEOUT_MILLIS);
            socket.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
            Wire wire = new Wire(socket);
            wire.expectPop("greeting");                             // RFC 1939 §4
            wire.pop("USER " + user);                               // RFC 1939 §7
            wire.pop("PASS " + password);                           // RFC 1939 §7
            String stat = wire.pop("STAT");                         // RFC 1939 §5: +OK nn mm
            int count = Integer.parseInt(stat.split(" ")[1]);
            boolean found = false;
            for (int i = 1; i <= count && !found; i++) {
                wire.pop("RETR " + i);                              // RFC 1939 §5
                found = wire.readMultiline().contains(text);
            }
            wire.pop("QUIT");                                       // RFC 1939 §6 (no DELE: nothing is removed)
            return found;
        }
    }

    // ---- plumbing ----

    private static Socket connectWithRetry(InetSocketAddress server) throws Exception {
        Instant deadline = Instant.now().plus(CONNECT_RETRY);
        while (true) {
            Socket socket = new Socket();
            try {
                InetSocketAddress resolved = new InetSocketAddress(server.getHostString(), server.getPort());
                socket.connect(resolved, SOCKET_TIMEOUT_MILLIS);
                socket.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
                return socket;
            } catch (IOException e) {
                socket.close();
                if (Instant.now().isAfter(deadline)) {
                    throw new ScenarioFailure("cannot connect to " + server + ": " + e);
                }
                Thread.sleep(1000);
            }
        }
    }

    private static InetSocketAddress hostPort(String text, int defaultPort) {
        int colon = text.lastIndexOf(':');
        if (colon > 0 && text.indexOf(':') == colon) {
            return InetSocketAddress.createUnresolved(text.substring(0, colon),
                    Integer.parseInt(text.substring(colon + 1)));
        }
        return InetSocketAddress.createUnresolved(text, defaultPort);
    }

    /** One connection: reads CRLF lines, writes commands with an explicit CRLF. */
    private static final class Wire {
        private final InputStream in;
        private final OutputStream out;

        Wire(Socket socket) throws IOException {
            this.in = new BufferedInputStream(socket.getInputStream());
            this.out = socket.getOutputStream();
        }

        void write(String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        String readLine() throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    break;
                }
                line.write(b);
            }
            if (b == -1 && line.size() == 0) {
                throw new IOException("connection closed");
            }
            String s = line.toString(StandardCharsets.ISO_8859_1);
            return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
        }

        void smtp(String command, int expected) throws IOException {
            smtp(command, expected, command);
        }

        /** {@code shown} replaces the command in failure messages (keeps AUTH secrets out of the output). */
        void smtp(String command, int expected, String shown) throws IOException {
            write(command + CRLF);
            expectSmtp(expected, shown);
        }

        void expectSmtp(int expected) throws IOException {
            expectSmtp(expected, "(after data / greeting)");
        }

        /** RFC 5321 §4.2.1: "250-" continues a multi-line reply, "250 " ends it. */
        private void expectSmtp(int expected, String after) throws IOException {
            String line;
            do {
                line = readLine();
            } while (line.length() > 3 && line.charAt(3) == '-');
            if (!line.startsWith(expected + "")) {
                throw new ScenarioFailure("SMTP " + after + ": expected " + expected + " but got \"" + line + "\"");
            }
        }

        String pop(String command) throws IOException {
            write(command + CRLF);
            return expectPop(command.startsWith("PASS ") ? "PASS ****" : command);
        }

        String expectPop(String after) throws IOException {
            String line = readLine();
            if (!line.startsWith("+OK")) {
                throw new ScenarioFailure("POP3 " + after + ": " + line);
            }
            return line;
        }

        /** RFC 1939 §3: multi-line response ends with "." and dot-stuffed lines lose one leading dot. */
        String readMultiline() throws IOException {
            StringBuilder text = new StringBuilder();
            while (true) {
                String line = readLine();
                if (line.equals(".")) {
                    return text.toString();
                }
                text.append(line.startsWith(".") ? line.substring(1) : line).append('\n');
            }
        }
    }

    private static final class ScenarioFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ScenarioFailure(String message) {
            super(message);
        }
    }
}
