package kkachi.queue.bounce;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import kkachi.queue.Envelope;
import kkachi.queue.transport.RecipientResult;

/**
 * Builds a delivery status notification (bounce) message.
 *
 * <p>Layout: RFC 6522 §3 multipart/report with three parts: a human readable text, a
 * message/delivery-status part (RFC 3464 §2.1 to §2.3), and the original headers (RFC 6522 §5.2.2).
 */
public final class DsnBuilder {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] CRLF = {'\r', '\n'};

    private final String myhostname;
    private final Clock clock;

    public DsnBuilder(String myhostname, Clock clock) {
        this.myhostname = myhostname;
        this.clock = clock;
    }

    /**
     * Builds the complete bounce message (headers, blank line, body), ending in CRLF.
     *
     * @throws IllegalArgumentException when the original sender is the null sender; a bounce to
     *     a bounce must never be created (RFC 5321 §4.5.5), so callers must check first
     */
    public byte[] build(Envelope original, byte[] originalMessage, List<RecipientResult> failed) {
        if (original.sender().isEmpty()) {
            throw new IllegalArgumentException("original sender is the null sender; do not bounce");
        }
        String boundary = newBoundary(original.queueId(), originalMessage);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        // RFC 5322 §3.6 header fields; RFC 3834 §5 Auto-Submitted marks this as machine-generated.
        line(out, "From: MAILER-DAEMON@" + myhostname);
        line(out, "To: <" + clean(original.sender()) + ">");
        line(out, "Subject: Undelivered Mail Returned to Sender");
        line(out, "Date: " + rfc5322(clock.instant()));
        line(out, "Message-ID: <" + clock.millis() + "." + randomHex(8) + "@" + myhostname + ">");
        line(out, "Auto-Submitted: auto-replied");
        line(out, "MIME-Version: 1.0");
        // RFC 6522 §3: multipart/report with report-type=delivery-status.
        line(out, "Content-Type: multipart/report; report-type=delivery-status; boundary=\"" + boundary + "\"");
        line(out, "");

        // Part 1: human readable.
        line(out, "--" + boundary);
        line(out, "Content-Type: text/plain; charset=us-ascii");
        line(out, "");
        line(out, "This is the mail system at host " + myhostname + ".");
        line(out, "");
        line(out, "Your message could not be delivered to the following recipients:");
        line(out, "");
        for (RecipientResult r : failed) {
            line(out, "<" + clean(r.recipient().toString()) + ">: " + clean(r.reply()));
        }
        line(out, "");

        // Part 2: RFC 3464 §2.1 per-message fields, then §2.3 per-recipient fields.
        line(out, "--" + boundary);
        line(out, "Content-Type: message/delivery-status");
        line(out, "");
        line(out, "Reporting-MTA: dns; " + myhostname);
        line(out, "Arrival-Date: " + rfc5322(original.arrival()));
        line(out, "");
        for (RecipientResult r : failed) {
            line(out, "Final-Recipient: rfc822; " + clean(r.recipient().toString()));
            line(out, "Action: failed");
            line(out, "Status: " + clean(r.status()));
            if (!r.remoteMta().isEmpty()) {
                line(out, "Remote-MTA: dns; " + clean(r.remoteMta()));
                line(out, "Diagnostic-Code: smtp; " + clean(r.reply()));
            }
            line(out, "");
        }

        // Part 3: original header section only (RFC 6522 §5.2.2 text/rfc822-headers).
        line(out, "--" + boundary);
        line(out, "Content-Type: text/rfc822-headers");
        line(out, "");
        writeHeaders(out, originalMessage);
        line(out, "");
        line(out, "--" + boundary + "--");
        return out.toByteArray();
    }

    private static String rfc5322(Instant instant) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    /** Replaces CR, LF and other control characters from untrusted text with a space. */
    private static String clean(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean control = c < 0x20 || c == 0x7f;
            sb.append(control ? ' ' : c < 0x80 ? c : '?');
        }
        return sb.toString();
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** RFC 2046 §5.1.1: the boundary must not appear in the encapsulated parts. */
    private static String newBoundary(String queueId, byte[] original) {
        String text = new String(original, StandardCharsets.ISO_8859_1);
        String boundary;
        do {
            boundary = "=_kkachi_" + queueId + "_" + randomHex(8);
        } while (text.contains(boundary));
        return boundary;
    }

    /** Copies the bytes before the first empty line, normalising line endings to CRLF. */
    private static void writeHeaders(ByteArrayOutputStream out, byte[] msg) {
        int i = 0;
        while (i < msg.length) {
            int end = i;
            while (end < msg.length && msg[end] != '\n') {
                end++;
            }
            int contentEnd = end;
            if (contentEnd > i && msg[contentEnd - 1] == '\r') {
                contentEnd--;
            }
            if (contentEnd == i) {
                return; // empty line: end of the header section (RFC 5322 §2.1)
            }
            out.write(msg, i, contentEnd - i);
            out.write(CRLF, 0, 2);
            i = end + 1;
        }
    }

    private static void line(ByteArrayOutputStream out, String text) {
        byte[] b = text.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
        out.write(CRLF, 0, 2);
    }
}
