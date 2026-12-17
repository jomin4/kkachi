package kkachi.smtp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Reads SMTP command lines byte by byte, without any buffering of its own, so that bytes after
 * the line (such as a pipelined DATA body) stay available on the same stream.
 */
public final class CommandLineReader {

    /** RFC 5321 §4.5.3.1.4: command line is at most 512 octets including CRLF. */
    private static final int MAX_LINE = 512;

    private final InputStream in;

    public CommandLineReader(InputStream in) {
        this.in = in;
    }

    /** The underlying stream, to hand over to {@link DataReader}. */
    public InputStream getStream() {
        return in;
    }

    /**
     * Reads one line without its terminator (CRLF, or a bare LF for hand-typed sessions).
     *
     * @return the line, or empty at EOF (also when EOF cuts a line short)
     * @throws LineTooLongException the line was over 512 bytes; the rest of it has been discarded
     */
    public Optional<String> readLine() throws IOException, LineTooLongException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int count = 0;
        boolean tooLong = false;
        while (true) {
            int b = in.read();
            if (b < 0) {
                if (tooLong) {
                    throw new LineTooLongException();
                }
                return Optional.empty();
            }
            count++;
            if (b == '\n') {
                break;
            }
            if (count > MAX_LINE) {
                tooLong = true;
            } else {
                buf.write(b);
            }
        }
        if (tooLong || count > MAX_LINE) {
            throw new LineTooLongException();
        }
        byte[] bytes = buf.toByteArray();
        int len = bytes.length;
        if (len > 0 && bytes[len - 1] == '\r') {
            len--;
        }
        return Optional.of(new String(bytes, 0, len, StandardCharsets.US_ASCII));
    }
}
