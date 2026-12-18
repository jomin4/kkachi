package kkachi.pop3;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A raw-socket POP3 client for tests. Reads time out after 5 seconds so tests never hang. */
public final class Pop3TestClient implements AutoCloseable {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    private Pop3TestClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    public static Pop3TestClient connect(int port) {
        try {
            Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
            s.setSoTimeout(5000);
            return new Pop3TestClient(s);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes the text as US-ASCII bytes, exactly as given (the caller adds the line end). */
    public void send(String rawWithCrlf) {
        try {
            out.write(rawWithCrlf.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads one line, without its line end (CRLF or bare LF). */
    public String readLine() {
        try {
            return stripEnd(readRawLine());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads lines up to the lone "." line (not included); dot-stuffing is left as received. */
    public List<String> readMultiline() {
        List<String> lines = new ArrayList<>();
        String line;
        while (!(line = readLine()).equals(".")) {
            lines.add(line);
        }
        return lines;
    }

    /**
     * Reads the bytes of a multi-line body, up to and including the terminating ".\r\n" line,
     * exactly as received. The status line must have been read already.
     */
    public byte[] readMultilineBytes() {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        try {
            while (true) {
                byte[] line = readRawLine();
                all.write(line);
                if (stripEnd(line).equals(".")) {
                    return all.toByteArray();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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

    private byte[] readRawLine() throws IOException {
        ByteArrayOutputStream sb = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("connection closed; partial line: " + sb);
            }
            sb.write(b);
            if (b == '\n') {
                return sb.toByteArray();
            }
        }
    }

    private static String stripEnd(byte[] line) {
        int end = line.length;
        if (end > 0 && line[end - 1] == '\n') {
            end--;
        }
        if (end > 0 && line[end - 1] == '\r') {
            end--;
        }
        return new String(line, 0, end, StandardCharsets.ISO_8859_1);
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
