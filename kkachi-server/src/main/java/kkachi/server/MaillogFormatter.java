package kkachi.server;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;

/**
 * One-line maillog style formatter (spec 9):
 * {@code 2026-12-17T20:00:00.123+09:00 INFO  smtpd[c12] connect from ...}.
 * The logger name is followed directly by the message; session messages start with "[cN] ".
 * Control characters in the message are escaped as {@code \xNN} so that text from a client
 * (a raw CR, an ESC sequence) can neither forge a log line nor drive the terminal.
 */
public final class MaillogFormatter extends Formatter {

    // "xxx" (not "XXX") so that UTC prints +00:00 instead of Z.
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx");

    @Override
    public String format(LogRecord record) {
        StringBuilder sb = new StringBuilder();
        sb.append(TIME.format(record.getInstant().atZone(ZoneId.systemDefault())))
                .append(' ').append(String.format("%-5s", levelName(record.getLevel()))).append(' ')
                .append(record.getLoggerName() == null ? "" : record.getLoggerName())
                .append(escapeControls(formatMessage(record)))
                .append(System.lineSeparator());
        if (record.getThrown() != null) {
            StringWriter trace = new StringWriter();
            record.getThrown().printStackTrace(new PrintWriter(trace));
            sb.append(trace);
        }
        return sb.toString();
    }

    /** Replaces every char below 0x20 and 0x7F (DEL) with {@code \xNN}. */
    private static String escapeControls(String text) {
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                if (sb == null) {
                    sb = new StringBuilder(text.length() + 8).append(text, 0, i);
                }
                sb.append(String.format("\\x%02x", (int) c));
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? text : sb.toString();
    }

    private static String levelName(Level level) {
        if (level == Level.WARNING) {
            return "WARN";
        }
        if (level == Level.SEVERE) {
            return "ERROR";
        }
        return level.getName();
    }
}
