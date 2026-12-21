package kkachi.smtp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLSocket;

/** A raw-socket SMTP client for tests. Reads time out after 5 seconds so tests never hang. */
public final class SmtpTestClient implements AutoCloseable {

    private Socket socket;
    private InputStream in;
    private OutputStream out;

    private SmtpTestClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    public static SmtpTestClient connect(int port) {
        try {
            Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
            s.setSoTimeout(5000);
            return new SmtpTestClient(s);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Starts client TLS on the same connection; call after the server's 220 to STARTTLS.
     * Later sends and reads go over TLS. The server certificate is not checked (tests only).
     */
    public void upgradeToTls() {
        try {
            SSLSocket tls = (SSLSocket) TestTls.trustAllSocketFactory().createSocket(
                    socket, socket.getInetAddress().getHostAddress(), socket.getPort(), true);
            tls.setUseClientMode(true);
            tls.startHandshake();
            socket = tls;
            in = tls.getInputStream();
            out = tls.getOutputStream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The negotiated TLS protocol, such as {@code TLSv1.3}; only after {@link #upgradeToTls()}. */
    public String tlsProtocol() {
        if (!(socket instanceof SSLSocket tls)) {
            throw new IllegalStateException("TLS is not active");
        }
        return tls.getSession().getProtocol();
    }

    /** Writes the text as US-ASCII bytes, exactly as given. */
    public void send(String raw) {
        sendBytes(raw.getBytes(StandardCharsets.US_ASCII));
    }

    public void sendBytes(byte[] bytes) {
        try {
            out.write(bytes);
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads one whole reply, possibly multi-line, with CRLFs; ends at the line whose 4th char is a space. */
    public String readReply() {
        StringBuilder reply = new StringBuilder();
        try {
            while (true) {
                String line = readLine();
                reply.append(line);
                if (line.length() >= 4 && line.charAt(3) == ' ') {
                    return reply.toString();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public int replyCode() {
        return Integer.parseInt(readReply().substring(0, 3));
    }

    /** True when a read returns end-of-stream within the timeout. */
    public boolean isClosedByServer() {
        try {
            return in.read() < 0;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * Reads until the server closes the connection (end-of-stream or reset) and returns the
     * bytes that came before the close, or null if the connection is still open at the timeout.
     */
    public byte[] readUntilClosed() {
        ByteArrayOutputStream seen = new ByteArrayOutputStream();
        try {
            while (true) {
                int b = in.read();
                if (b < 0) {
                    return seen.toByteArray();
                }
                seen.write(b);
            }
        } catch (SocketTimeoutException e) {
            return null;
        } catch (IOException e) {
            return seen.toByteArray(); // reset by the server also means closed
        }
    }

    private String readLine() throws IOException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("connection closed; partial reply: " + sb);
            }
            sb.append((char) b);
            if (b == '\n') {
                return sb.toString();
            }
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
