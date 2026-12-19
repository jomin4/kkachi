package kkachi.queue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.queue.RecipientState.Status;
import kkachi.store.BodyType;

/** Reads and writes the line-based envelope file (UTF-8, LF, fixed key order). */
public final class EnvelopeCodec {
    private static final String[] KEYS = {"version", "id", "sender", "arrival", "size", "body", "attempts", "next"};

    private EnvelopeCodec() {
    }

    public static byte[] write(Envelope e) {
        StringBuilder sb = new StringBuilder();
        sb.append("version=1\n");
        sb.append("id=").append(e.queueId()).append('\n');
        sb.append("sender=").append(e.sender()).append('\n');
        sb.append("arrival=").append(e.arrival()).append('\n');
        sb.append("size=").append(e.size()).append('\n');
        sb.append("body=").append(e.body().keyword()).append('\n');
        sb.append("attempts=").append(e.attempts()).append('\n');
        sb.append("next=").append(e.nextAttempt()).append('\n');
        for (RecipientState r : e.recipients()) {
            sb.append("rcpt=").append(r.status().name().toLowerCase(Locale.ROOT)).append(' ')
                    .append(r.attempts()).append(' ')
                    .append(r.address()).append(' ')
                    .append(r.relay()).append(' ')
                    .append(blankControls(r.lastReply())).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static Envelope read(byte[] bytes) throws EnvelopeFormatException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.endsWith("\n")) {
            throw new EnvelopeFormatException("envelope must end with LF");
        }
        String[] lines = text.substring(0, text.length() - 1).split("\n", -1);
        if (lines.length < KEYS.length) {
            throw new EnvelopeFormatException("missing key: " + KEYS[lines.length]);
        }
        String[] values = new String[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) {
            String prefix = KEYS[i] + "=";
            if (!lines[i].startsWith(prefix)) {
                throw new EnvelopeFormatException("expected key " + KEYS[i] + " at line " + (i + 1));
            }
            values[i] = lines[i].substring(prefix.length());
        }
        if (!values[0].equals("1")) {
            throw new EnvelopeFormatException("unsupported version: " + values[0]);
        }
        try {
            List<RecipientState> recipients = new ArrayList<>();
            for (int i = KEYS.length; i < lines.length; i++) {
                if (!lines[i].startsWith("rcpt=")) {
                    throw new EnvelopeFormatException("unknown key at line " + (i + 1));
                }
                recipients.add(readRecipient(lines[i].substring("rcpt=".length())));
            }
            return new Envelope(values[1], values[2], Instant.parse(values[3]), Long.parseLong(values[4]),
                    BodyType.fromKeyword(values[5]), Integer.parseInt(values[6]), Instant.parse(values[7]),
                    recipients);
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw new EnvelopeFormatException("bad envelope value: " + e.getMessage(), e);
        }
    }

    private static RecipientState readRecipient(String line) throws EnvelopeFormatException {
        String[] f = line.split(" ", 5);
        if (f.length != 5) {
            throw new EnvelopeFormatException("bad rcpt line");
        }
        try {
            Status status = Status.valueOf(f[0].toUpperCase(Locale.ROOT));
            if (!f[0].equals(f[0].toLowerCase(Locale.ROOT))) {
                throw new EnvelopeFormatException("status must be lowercase: " + f[0]);
            }
            return new RecipientState(MailAddress.parse(f[2]), status, Integer.parseInt(f[1]), f[3], f[4]);
        } catch (AddressSyntaxException e) {
            throw new EnvelopeFormatException("bad recipient address: " + f[2], e);
        } catch (IllegalArgumentException e) {
            throw new EnvelopeFormatException("bad rcpt line: " + e.getMessage(), e);
        }
    }

    private static String blankControls(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7F ? ' ' : c);
        }
        return sb.toString();
    }
}
