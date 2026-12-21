package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** AUTH PLAIN and AUTH LOGIN on the submission port (RFC 4954, RFC 4616; spec sections 7.4, 8). */
class SmtpAuthTest {

    private static final String OK = "235 2.7.0 Authentication successful\r\n";
    private static final String INVALID = "535 5.7.8 Authentication credentials invalid\r\n";
    private static final String ALICE_PLAIN = b64("\0alice@kkachi.test\0alice-pw");

    @TempDir Path mailRoot;

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Collects the messages logged to "smtpd" while it is open. */
    private static final class LogCapture implements AutoCloseable {
        final List<String> messages = new CopyOnWriteArrayList<>();
        private final Logger smtpd = Logger.getLogger("smtpd");
        private final Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                messages.add(r.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };

        LogCapture() {
            smtpd.addHandler(handler);
        }

        @Override
        public void close() {
            smtpd.removeHandler(handler);
        }
    }

    /** Greeting, EHLO, STARTTLS, TLS handshake, EHLO again. */
    private static void tlsSession(SmtpTestClient c) {
        c.readReply();
        c.send("EHLO c.test\r\n");
        c.readReply();
        c.send("STARTTLS\r\n");
        assertThat(c.readReply()).startsWith("220");
        c.upgradeToTls();
        c.send("EHLO c.test\r\n");
        assertThat(c.readReply()).contains("AUTH PLAIN LOGIN");
    }

    private SmtpServerFixture start() {
        return SmtpServerFixture.startSubmission(mailRoot);
    }

    @Test
    void authBeforeTlsIs538() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("AUTH PLAIN x\r\n");
            assertThat(c.readReply()).isEqualTo(
                    "538 5.7.11 Encryption required for requested authentication mechanism\r\n");
        }
    }

    @Test
    void authAfterHeloIs503() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("HELO c.test\r\n");
            assertThat(c.readReply()).startsWith("250");
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: need EHLO first\r\n");
        }
    }

    @Test
    void authBeforeEhloOverTlsIs503() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("STARTTLS\r\n");
            c.readReply();
            c.upgradeToTls();
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: need EHLO first\r\n");
        }
    }

    @Test
    void plainWithInitialResponse() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void plainWithoutInitialResponse() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN\r\n");
            assertThat(c.readReply()).isEqualTo("334 \r\n");
            c.send(ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void loginMechanism() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH LOGIN\r\n");
            assertThat(c.readReply()).isEqualTo("334 VXNlcm5hbWU6\r\n");
            c.send(b64("alice@kkachi.test") + "\r\n");
            assertThat(c.readReply()).isEqualTo("334 UGFzc3dvcmQ6\r\n");
            c.send(b64("alice-pw") + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void loginWithInitialUsername() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("auth login " + b64("alice@kkachi.test") + "\r\n");
            assertThat(c.readReply()).isEqualTo("334 UGFzc3dvcmQ6\r\n");
            c.send(b64("alice-pw") + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void wrongPasswordIs535() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + b64("\0alice@kkachi.test\0wrong") + "\r\n");
            assertThat(c.readReply()).isEqualTo(INVALID);
        }
    }

    @Test
    void unknownUserIs535() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH LOGIN\r\n");
            c.readReply();
            c.send(b64("nobody@kkachi.test") + "\r\n");
            c.readReply();
            c.send(b64("alice-pw") + "\r\n");
            assertThat(c.readReply()).isEqualTo(INVALID);
        }
    }

    @Test
    void emptyInitialResponseIsInvalidCredentials() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN =\r\n");
            assertThat(c.readReply()).isEqualTo(INVALID);
        }
    }

    @Test
    void utf8PasswordWorks() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + b64("\0hangul@kkachi.test\0비밀번호") + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void authzidDifferentFromAuthcidIs535() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + b64("bob@kkachi.test\0alice@kkachi.test\0alice-pw") + "\r\n");
            assertThat(c.readReply()).isEqualTo(INVALID);
        }
    }

    @Test
    void authzidSameAsAuthcidIgnoringCaseIs235() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + b64("Alice@KKACHI.test\0alice@kkachi.test\0alice-pw") + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void cancelIs501() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH LOGIN\r\n");
            assertThat(c.readReply()).startsWith("334");
            c.send("*\r\n");
            assertThat(c.readReply()).isEqualTo("501 5.0.0 Authentication cancelled\r\n");
            // the session goes on and AUTH can be tried again
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void badBase64Is501() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN !!!\r\n");
            assertThat(c.readReply()).isEqualTo("501 5.5.2 Cannot decode response\r\n");
        }
    }

    @Test
    void unknownMechanismIs504() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH CRAM-MD5\r\n");
            assertThat(c.readReply()).isEqualTo("504 5.5.4 Unrecognized authentication type\r\n");
        }
    }

    @Test
    void bareAuthIs504() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH\r\n");
            assertThat(c.readReply()).isEqualTo("504 5.5.4 Unrecognized authentication type\r\n");
        }
    }

    @Test
    void malformedAuthLinesAreMaskedInLog() {
        try (LogCapture log = new LogCapture(); SmtpServerFixture f = start();
                SmtpTestClient c = f.connect()) {
            tlsSession(c);
            // replies are whatever the dispatcher gives these lines; only the log is checked
            c.send("AUTH\tPLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).startsWith("500");
            c.send(" AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).startsWith("500");
            c.send("AUTH PLAIN\t" + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).startsWith("504");
            c.send("AUTH\0PLAIN\0" + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).startsWith("500");
            c.send("AUTH " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).startsWith("504");
            c.send("AUTH" + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).startsWith("500");
            // a short, token-shaped credential in the mechanism slot ("\0a\0b" is AGEAYg==)
            c.send("AUTH AGEAYg\r\n");
            assertThat(c.readReply()).startsWith("504");
            // only PLAIN and LOGIN are ever named in the log
            c.send("AUTH CRAM-MD5 x\r\n");
            assertThat(c.readReply()).isEqualTo("504 5.5.4 Unrecognized authentication type\r\n");
            c.send("QUIT\r\n");
            c.readReply();
            List<String> messages = List.copyOf(log.messages);
            String upper = ALICE_PLAIN.toUpperCase(java.util.Locale.ROOT);
            assertThat(messages).noneSatisfy(m -> assertThat(m).containsAnyOf(
                    ALICE_PLAIN, upper, ALICE_PLAIN.substring(0, 12), upper.substring(0, 12)));
            assertThat(messages).noneSatisfy(m ->
                    assertThat(m.toUpperCase(java.util.Locale.ROOT)).containsAnyOf("AGEAYG", "CRAM-MD5"));
            assertThat(messages.stream().filter(m -> m.endsWith("< AUTH PLAIN ***"))).hasSize(4);
            assertThat(messages.stream().filter(m -> m.endsWith("< AUTH ***"))).hasSize(4);
        }
    }

    @Test
    void lineAfterAnAbortedAuthIsMaskedInLog() {
        String pipelined = b64("alice-pw");
        try (LogCapture log = new LogCapture(); SmtpServerFixture f = start();
                SmtpTestClient c = f.connect()) {
            tlsSession(c);
            // the AUTH ends at once with 501, so the pipelined exchange line is read as a command
            c.send("AUTH PLAIN !!!\r\n" + pipelined + "\r\n");
            assertThat(c.readReply()).isEqualTo("501 5.5.2 Cannot decode response\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Command unrecognized\r\n");
            // the same after an exchange line that is too long
            c.send("AUTH PLAIN\r\n");
            assertThat(c.readReply()).isEqualTo("334 \r\n");
            c.send("A".repeat(13000) + "\r\n" + pipelined + "\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.6 Authentication Exchange line is too long\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Command unrecognized\r\n");
            c.send("NOOP\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.0.0 Ok\r\n");
            c.send("QUIT\r\n");
            c.readReply();
            List<String> messages = List.copyOf(log.messages);
            assertThat(messages).noneSatisfy(m -> assertThat(m).contains(pipelined));
            assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< NOOP"));
        }
    }

    @Test
    void mtaPortStillLogsUnknownCommands() {
        try (LogCapture log = new LogCapture();
                SmtpServerFixture f = SmtpServerFixture.start(mailRoot); SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("XYZZY plugh\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Command unrecognized\r\n");
            c.send("QUIT\r\n");
            c.readReply();
            assertThat(List.copyOf(log.messages)).anySatisfy(m -> assertThat(m).endsWith("< XYZZY plugh"));
        }
    }

    @Test
    void secondAuthIs503() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: already authenticated\r\n");
        }
    }

    @Test
    void authDuringTransactionIs503() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).startsWith("250");
            c.send("AUTH LOGIN\r\n");
            assertThat(c.readReply()).isEqualTo(
                    "503 5.5.1 Error: AUTH not allowed during a mail transaction\r\n");
        }
    }

    @Test
    void threeFailuresClose() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            String wrong = "AUTH PLAIN " + b64("\0alice@kkachi.test\0wrong") + "\r\n";
            c.send(wrong);
            assertThat(c.readReply()).isEqualTo(INVALID);
            c.send(wrong);
            assertThat(c.readReply()).isEqualTo(INVALID);
            c.send(wrong);
            assertThat(c.readReply()).isEqualTo("421 4.7.0 Error: too many authentication failures\r\n");
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void longAuthLineIsAccepted() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            String line = "AUTH PLAIN " + b64("\0alice@kkachi.test\0" + "x".repeat(6000)) + "\r\n";
            assertThat(line.length()).isGreaterThan(8000);
            c.send(line);
            assertThat(c.readReply()).isEqualTo(INVALID);
        }
    }

    @Test
    void tooLongAuthExchangeLineIs500() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN\r\n");
            assertThat(c.readReply()).isEqualTo("334 \r\n");
            c.send("A".repeat(13000) + "\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.6 Authentication Exchange line is too long\r\n");
            // the exchange is over and was not counted as a failure: AUTH works again
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo(OK);
        }
    }

    @Test
    void tooLongCommandLineIs500LineTooLong() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("AUTH PLAIN " + "A".repeat(13000) + "\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Line too long\r\n");
        }
    }

    @Test
    void longNonAuthCommandStill500() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("NOOP " + "x".repeat(600) + "\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Line too long\r\n");
            // exactly 512 bytes with CRLF is still accepted (RFC 5321 §4.5.3.1.4)
            c.send("NOOP " + "x".repeat(505) + "\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.0.0 Ok\r\n");
            c.send("NOOP " + "x".repeat(506) + "\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Line too long\r\n");
        }
    }

    @Test
    void mtaPortAuthStill502() {
        try (SmtpServerFixture f = SmtpServerFixture.start(mailRoot); SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
            assertThat(c.readReply()).isEqualTo("502 5.5.1 Command not implemented\r\n");
            c.send("AUTH PLAIN " + "A".repeat(600) + "\r\n");
            assertThat(c.readReply()).isEqualTo("500 5.5.2 Line too long\r\n");
        }
    }

    @Test
    void logNeverShowsSecrets() {
        try (LogCapture log = new LogCapture(); SmtpServerFixture f = start()) {
            try (SmtpTestClient c = f.connect()) {
                tlsSession(c);
                c.send("AUTH PLAIN " + ALICE_PLAIN + "\r\n");
                assertThat(c.readReply()).isEqualTo(OK);
                c.send("QUIT\r\n");
                c.readReply();
            }
            try (SmtpTestClient c = f.connect()) {
                tlsSession(c);
                c.send("AUTH LOGIN\r\n");
                c.readReply();
                c.send(b64("alice@kkachi.test") + "\r\n");
                c.readReply();
                c.send(b64("alice-pw") + "\r\n");
                assertThat(c.readReply()).isEqualTo(OK);
                c.send("QUIT\r\n");
                c.readReply();
            }
            try (SmtpTestClient c = f.connect()) {
                tlsSession(c);
                c.send("AUTH PLAIN " + b64("\0alice@kkachi.test\0alice-pw-wrong") + "\r\n");
                assertThat(c.readReply()).isEqualTo(INVALID);
                c.send("QUIT\r\n");
                c.readReply();
            }
            try (SmtpTestClient c = f.connect()) {
                tlsSession(c);
                c.send("AUTH PLAIN\r\n");
                assertThat(c.readReply()).isEqualTo("334 \r\n");
                c.send(ALICE_PLAIN + "\r\n");
                assertThat(c.readReply()).isEqualTo(OK);
                c.send("QUIT\r\n");
                c.readReply();
            }
            try (SmtpTestClient c = f.connect()) {
                tlsSession(c);
                c.send("auth login " + b64("alice@kkachi.test") + "\r\n");
                c.readReply();
                c.send(b64("alice-pw") + "\r\n");
                assertThat(c.readReply()).isEqualTo(OK);
                c.send("QUIT\r\n");
                c.readReply();
            }
            List<String> messages = List.copyOf(log.messages);
            assertThat(messages).noneSatisfy(m -> assertThat(m).containsAnyOf(
                    "alice-pw", ALICE_PLAIN, b64("alice-pw"), b64("alice@kkachi.test")));
            assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< AUTH PLAIN ***"));
            assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< AUTH LOGIN"));
            assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< AUTH PLAIN"));
            assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< AUTH LOGIN ***"));
            assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< ***"));
            assertThat(messages).anySatisfy(m ->
                    assertThat(m).endsWith("auth ok: method=PLAIN, user=alice@kkachi.test"));
            assertThat(messages).anySatisfy(m ->
                    assertThat(m).endsWith("auth ok: method=LOGIN, user=alice@kkachi.test"));
            assertThat(messages).anySatisfy(m ->
                    assertThat(m).endsWith("auth failed: method=PLAIN from 127.0.0.1"));
        }
    }
}
