package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;

class MaillogFormatterTest {

    private static LogRecord record(Level level, String logger, String message) {
        LogRecord r = new LogRecord(level, message);
        r.setLoggerName(logger);
        r.setInstant(Instant.parse("2026-12-17T11:00:00.123Z"));
        return r;
    }

    @Test
    void formatsLikeMaillog() {
        String line = new MaillogFormatter()
                .format(record(Level.INFO, "smtpd", "[c12] connect from [127.0.0.1]:5"));
        assertThat(line).matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}[+-]\\d{2}:\\d{2} INFO  "
                + "smtpd\\[c12\\] connect from \\[127\\.0\\.0\\.1\\]:5\\R$");
    }

    @Test
    void mapsWarningToWarn() {
        String line = new MaillogFormatter().format(record(Level.WARNING, "smtpd", "[c1] x"));
        assertThat(line).contains(" WARN  smtpd[c1] x");
    }

    @Test
    void mapsSevereToErrorAndPrintsStackTrace() {
        LogRecord r = record(Level.SEVERE, "kkachi", ": boom");
        r.setThrown(new IllegalStateException("bad"));
        String text = new MaillogFormatter().format(r);
        assertThat(text).contains(" ERROR kkachi: boom").contains("IllegalStateException: bad");
    }

    @Test
    void escapesControlCharactersInMessage() {
        String line = new MaillogFormatter()
                .format(record(Level.INFO, "smtpd", "[c1] < NOOP\r\u001b[2J\u0000\u007f\tx"));
        assertThat(line).endsWith("smtpd[c1] < NOOP\\x0d\\x1b[2J\\x00\\x7f\\x09x" + System.lineSeparator());
    }

    @Test
    void keepsStackTraceLineBreaks() {
        LogRecord r = record(Level.SEVERE, "kkachi", ": boom");
        r.setThrown(new IllegalStateException("bad"));
        String text = new MaillogFormatter().format(r);
        assertThat(text).contains(": boom" + System.lineSeparator() + "java.lang.IllegalStateException: bad");
        assertThat(text.lines().count()).isGreaterThan(2);
    }
}
