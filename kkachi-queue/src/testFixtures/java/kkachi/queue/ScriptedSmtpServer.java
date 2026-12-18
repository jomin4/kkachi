package kkachi.queue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * A scripted SMTP peer for client tests. Sends the greeting, then one replier answer per received line.
 * A {@code null} answer closes the connection without a reply. After a 354 answer it swallows the message
 * up to CRLF "." CRLF and asks the replier about {@code "<END-OF-DATA>"}.
 */
public final class ScriptedSmtpServer implements AutoCloseable {

    private final ServerSocket server;
    private final String greeting;
    private final Function<String, String> replier;
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private final AtomicInteger connections = new AtomicInteger();

    private ScriptedSmtpServer(ServerSocket server, String greeting, Function<String, String> replier) {
        this.server = server;
        this.greeting = greeting;
        this.replier = replier;
    }

    public static ScriptedSmtpServer start(String greeting, Function<String, String> replier) throws IOException {
        ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        ScriptedSmtpServer s = new ScriptedSmtpServer(socket, greeting, replier);
        Thread.ofVirtual().name("scripted-smtp-accept").start(s::acceptLoop);
        return s;
    }

    public int port() {
        return server.getLocalPort();
    }

    /** Every byte received on every connection, as ISO-8859-1 text. */
    public String received() {
        synchronized (received) {
            return received.toString(StandardCharsets.ISO_8859_1);
        }
    }

    public int connections() {
        return connections.get();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                connections.incrementAndGet();
                Thread.ofVirtual().name("scripted-smtp-conn").start(() -> serve(client));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket client) {
        try (client) {
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            if (greeting != null) {
                send(out, greeting);
            }
            while (true) {
                String line = readLine(in);
                if (line == null) {
                    return;
                }
                String reply = replier.apply(line);
                if (reply == null) {
                    return;
                }
                send(out, reply);
                if (reply.startsWith("354")) {
                    swallowData(in);
                    String end = replier.apply("<END-OF-DATA>");
                    if (end == null) {
                        return;
                    }
                    send(out, end);
                } else if (line.equalsIgnoreCase("QUIT")) {
                    return;
                }
            }
        } catch (IOException e) {
            // the peer went away; nothing to do in a test double
        }
    }

    private static void send(OutputStream out, String text) throws IOException {
        out.write((text + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            record(b);
            if (b == '\n') {
                String s = line.toString(StandardCharsets.ISO_8859_1);
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            line.write(b);
        }
        return null;
    }

    private void swallowData(InputStream in) throws IOException {
        // The command line's CRLF counts as the start of the terminator.
        String tail = "\r\n";
        int b;
        while ((b = in.read()) >= 0) {
            record(b);
            tail = (tail + (char) b);
            if (tail.length() > 5) {
                tail = tail.substring(tail.length() - 5);
            }
            if (tail.equals("\r\n.\r\n")) {
                return;
            }
        }
    }

    private void record(int b) {
        synchronized (received) {
            received.write(b);
        }
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException e) {
            // already closed
        }
    }
}
