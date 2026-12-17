package kkachi.smtp;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads a message body after {@code 354}, up to and including the {@code CRLF . CRLF} end marker.
 * Never reads beyond the final LF of the marker, so pipelined commands stay in the stream.
 */
public final class DataReader {

    private enum State { LINE_START, MID, DOT, DOT_CR }

    private DataReader() {}

    public static DataResult read(InputStream in, long limit) throws IOException {
        Accumulator acc = new Accumulator(limit);
        State state = State.LINE_START;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("EOF before end of DATA");
            }
            switch (state) {
                case LINE_START -> {
                    if (b == '.') {
                        state = State.DOT;
                    } else {
                        state = acc.accept(b);
                    }
                }
                case DOT -> {
                    if (b == '\r') {
                        state = State.DOT_CR;
                    } else {
                        // The dot was stuffing (RFC 5321 §4.5.2); drop it and treat b normally.
                        state = acc.accept(b);
                    }
                }
                case DOT_CR -> {
                    if (b == '\n') {
                        // End marker CRLF . CRLF (RFC 5321 §4.1.1.4).
                        return acc.result();
                    }
                    // ".\r" followed by something else: stuffed dot dropped, CR is part of the body.
                    acc.accept('\r');
                    state = acc.accept(b);
                }
                case MID -> state = acc.accept(b);
            }
        }
    }

    /** Collects output bytes and tracks line structure. */
    private static final class Accumulator {
        private final long limit;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private long size;
        private boolean bare;
        private boolean prevCr;

        Accumulator(long limit) {
            this.limit = limit;
        }

        /** Appends one body byte and returns the state that follows it. */
        State accept(int b) {
            State next = State.MID;
            if (b == '\r') {
                if (prevCr) {
                    bare = true; // earlier CR had no LF (RFC 5321 §2.3.8)
                }
                prevCr = true;
            } else if (b == '\n') {
                if (prevCr) {
                    next = State.LINE_START; // only CRLF starts a new line
                } else {
                    bare = true; // RFC 5321 §2.3.8
                }
                prevCr = false;
            } else {
                if (prevCr) {
                    bare = true;
                }
                prevCr = false;
            }
            size++;
            if (size <= limit) {
                out.write(b);
            }
            return next;
        }

        DataResult result() {
            return new DataResult(out.toByteArray(), size, size > limit, bare);
        }
    }
}
