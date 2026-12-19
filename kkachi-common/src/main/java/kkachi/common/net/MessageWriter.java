package kkachi.common.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Writes a message as a dot-stuffed multi-line body: CRLF line ends, leading "." doubled, ending with ".".
 * Used by POP3 (RFC 1939 §3) and SMTP DATA (RFC 5321 §4.5.2).
 */
public final class MessageWriter {

    private static final int BUFFER_SIZE = 8192;

    private MessageWriter() {}

    public static void write(InputStream content, OutputStream out) throws IOException {
        byte[] in = new byte[BUFFER_SIZE];
        byte[] buf = new byte[BUFFER_SIZE];
        int used = 0;
        boolean atLineStart = true;
        boolean afterCr = false;
        int n;
        while ((n = content.read(in)) >= 0) {
            for (int i = 0; i < n; i++) {
                if (used > buf.length - 3) {
                    out.write(buf, 0, used);
                    used = 0;
                }
                byte b = in[i];
                if (b == '\n') {
                    if (!afterCr) {
                        buf[used++] = '\r'; // a bare LF becomes CRLF (spec section 7.2)
                    }
                    buf[used++] = '\n';
                    atLineStart = true;
                } else {
                    if (atLineStart && b == '.') {
                        buf[used++] = '.'; // RFC 1939 §3: a leading "." is doubled
                    }
                    buf[used++] = b;
                    atLineStart = false;
                }
                afterCr = b == '\r';
            }
        }
        if (!atLineStart) {
            out.write(buf, 0, used);
            used = 0;
            buf[used++] = '\r'; // the last line gets the line end it lacks
            buf[used++] = '\n';
        }
        out.write(buf, 0, used);
        out.write(new byte[] {'.', '\r', '\n'}); // RFC 1939 §3: the terminating line
        out.flush();
    }
}
