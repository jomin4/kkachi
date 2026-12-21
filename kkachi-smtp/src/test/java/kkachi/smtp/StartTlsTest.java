package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** STARTTLS on the submission port (RFC 3207; spec sections 6.4, 7.2, 7.3, 8). */
class StartTlsTest {

    private static final Duration LIMIT = Duration.ofSeconds(15);

    @TempDir Path mailRoot;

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

    /** Greeting, EHLO, STARTTLS -> 220, TLS handshake. */
    private static void upgrade(SmtpTestClient c) {
        c.readReply();
        c.send("EHLO c.test\r\n");
        c.readReply();
        c.send("STARTTLS\r\n");
        assertThat(c.readReply()).startsWith("220 2.0.0 Ready to start TLS");
        c.upgradeToTls();
    }

    @Test
    void ehloBeforeTlsOffersStartTlsButNotAuth() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            String reply = c.readReply();
            assertThat(reply).contains("250-STARTTLS").doesNotContain("AUTH");
            assertThat(reply).contains("250-SIZE 10240000", "250-8BITMIME");
        }
    }

    @Test
    void startTlsReplies220AndUpgrades() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            upgrade(c);
            c.send("EHLO c.test\r\n");
            String reply = c.readReply();
            assertThat(reply).startsWith("250-mail.kkachi.test")
                    .contains("AUTH PLAIN LOGIN").doesNotContain("STARTTLS");
            assertThat(c.tlsProtocol()).isIn("TLSv1.3", "TLSv1.2");
        }
    }

    @Test
    void startTlsBeforeEhloIs503() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("STARTTLS\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: need EHLO first\r\n");
        }
    }

    @Test
    void startTlsAfterHeloIs503() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("HELO c.test\r\n");
            assertThat(c.readReply()).startsWith("250");
            c.send("STARTTLS\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: need EHLO first\r\n");
        }
    }

    @Test
    void startTlsWithArgumentIs501() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("STARTTLS x\r\n");
            assertThat(c.readReply()).isEqualTo("501 5.5.4 Syntax: STARTTLS\r\n");
        }
    }

    @Test
    void secondStartTlsIs503() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            upgrade(c);
            c.send("EHLO c.test\r\n");
            assertThat(c.readReply()).startsWith("250");
            c.send("STARTTLS\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: TLS already active\r\n");
        }
    }

    @Test
    void stateIsResetAfterTls() {
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            upgrade(c);
            c.send("MAIL FROM:<a@kkachi.test>\r\n");
            assertThat(c.readReply()).isEqualTo("503 5.5.1 Error: need EHLO/HELO first\r\n");
        }
    }

    @Test
    void commandsPipelinedWithStartTlsAreDiscarded() {
        try (LogCapture log = new LogCapture();
                SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("STARTTLS\r\nNOOP\r\n");
            assertThat(c.readReply()).startsWith("220 2.0.0 Ready to start TLS");
            c.upgradeToTls();
            c.send("EHLO c.test\r\n");
            // the first reply over TLS answers EHLO, never the injected NOOP
            assertThat(c.readReply()).startsWith("250-mail.kkachi.test");
            assertThat(log.messages).anySatisfy(m -> assertThat(m).contains("discarded 6 bytes sent before TLS"));
            assertThat(log.messages).anySatisfy(m -> assertThat(m).contains("tls established: TLSv1."));
        }
    }

    @Test
    void handshakeFailureClosesQuietly() {
        assertTimeoutPreemptively(LIMIT, () -> {
            try (LogCapture log = new LogCapture();
                    SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                    SmtpTestClient c = f.connect()) {
                c.readReply();
                c.send("EHLO c.test\r\n");
                c.readReply();
                c.send("STARTTLS\r\n");
                assertThat(c.readReply()).startsWith("220");
                c.send("EHLO c.test\r\n"); // plain text where a TLS ClientHello belongs
                byte[] rest = c.readUntilClosed();
                assertThat(rest).as("server closed the connection").isNotNull();
                // TLS alert bytes are allowed, a plain-text SMTP reply is not
                assertThat(new String(rest, StandardCharsets.ISO_8859_1)).doesNotContainPattern("\\d{3}[ -]");
                // the session ended: nothing is left behind
                while (log.messages.stream().noneMatch(m -> m.contains("disconnect from"))) {
                    Thread.sleep(10);
                }
            }
        });
    }

    @Test
    void shutdownSends421OverTls() {
        assertTimeoutPreemptively(LIMIT, () -> {
            try (SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                    SmtpTestClient c = f.connect()) {
                upgrade(c);
                c.send("EHLO c.test\r\n");
                assertThat(c.readReply()).startsWith("250");
                Thread closer = Thread.ofPlatform().name("test-closer").start(f::close);
                assertThat(c.readReply()).startsWith("421 4.3.2");
                closer.join();
            }
        });
    }

    @Test
    void shutdownDoesNotHangWhenATlsWriteBlocks() {
        assertTimeoutPreemptively(LIMIT, () -> {
            try (LogCapture log = new LogCapture();
                    SmtpServerFixture f = SmtpServerFixture.startSubmission(mailRoot);
                    SmtpTestClient c = f.connect()) {
                upgrade(c);
                c.send("EHLO c.test\r\n");
                assertThat(c.readReply()).startsWith("250");
                // Pipeline NOOPs without reading a reply: once the socket buffers are full the
                // server's TLS write blocks while holding the TLS record lock
                AtomicLong sent = new AtomicLong();
                byte[] noops = "NOOP\r\n".repeat(1000).getBytes(StandardCharsets.US_ASCII);
                Thread flooder = Thread.ofPlatform().daemon(true).name("test-flooder").start(() -> {
                    try {
                        while (true) {
                            c.sendBytes(noops);
                            sent.addAndGet(noops.length);
                        }
                    } catch (RuntimeException e) {
                        // the server closed the connection
                    }
                });
                long last = -1;
                while (sent.get() != last) { // wait until both directions are stuck
                    last = sent.get();
                    Thread.sleep(500);
                }
                long start = System.nanoTime();
                f.server().close();
                Duration took = Duration.ofNanos(System.nanoTime() - start);
                assertThat(took).as("server close time").isLessThan(Duration.ofMillis(2500));
                assertThat(log.messages).anySatisfy(m -> assertThat(m).contains("disconnect from"));
                assertThat(c.readUntilClosed()).as("server closed the connection").isNotNull();
                flooder.join(5000);
            }
        });
    }

    @Test
    void mtaPortStillAnswers502() {
        try (SmtpServerFixture f = SmtpServerFixture.start(mailRoot);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            assertThat(c.readReply()).doesNotContain("STARTTLS", "AUTH");
            c.send("STARTTLS\r\n");
            assertThat(c.readReply()).isEqualTo("502 5.5.1 Command not implemented\r\n");
            c.send("AUTH PLAIN x\r\n");
            assertThat(c.readReply()).isEqualTo("502 5.5.1 Command not implemented\r\n");
        }
    }
}
