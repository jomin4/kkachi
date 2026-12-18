package kkachi.common.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Reads command lines byte by byte, without any buffering of its own, so that bytes after
 * the line (such as a pipelined message body) stay available on the same stream.
 */
public final class CommandLineReader {

    private final InputStream in;
    private final int maxLine;

    /**
     * @param in the stream to read from
     * @param maxLine the longest accepted line in bytes, including its line terminator
     */
    public CommandLineReader(InputStream in, int maxLine) {
        this.in = in;
        this.maxLine = maxLine;
    }

    /** The underlying stream, for reading whatever follows the command line. */
    public InputStream getStream() {
        return in;
    }

    /**
     * Reads one line without its terminator (CRLF, or a bare LF for hand-typed sessions).
     *
     * @return the line, or empty at EOF (also when EOF cuts a line short)
     * @throws LineTooLongException the line was over {@code maxLine} bytes; the rest of it has been discarded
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
            if (count > maxLine) {
                tooLong = true;
            } else {
                buf.write(b);
            }
        }
        if (tooLong || count > maxLine) {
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
