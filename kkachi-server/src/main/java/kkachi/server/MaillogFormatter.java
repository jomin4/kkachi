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
                .append(formatMessage(record))
                .append(System.lineSeparator());
        if (record.getThrown() != null) {
            StringWriter trace = new StringWriter();
            record.getThrown().printStackTrace(new PrintWriter(trace));
            sb.append(trace);
        }
        return sb.toString();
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
