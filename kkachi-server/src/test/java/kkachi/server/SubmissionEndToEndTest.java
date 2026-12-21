package kkachi.server;

import static kkachi.server.RelayFixture.await;
import static kkachi.server.RelayFixture.config;
import static kkachi.server.RelayFixture.fastQueue;
import static kkachi.server.RelayFixture.files;
import static kkachi.server.RelayFixture.queueEmpty;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import kkachi.queue.FakeMxResolver;
import kkachi.smtp.SmtpTestClient;
import kkachi.smtp.TestTls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The submission port on a real server (RFC 6409; spec 6.2, 9): a logged-in user on {@code a.test}
 * sends to {@code b.test}, and the mail crosses to a second server through a's queue. The receiving
 * port next to it stays exactly as in v0.3 (spec 7.6).
 */
class SubmissionEndToEndTest {

    private static final String MESSAGE = "From: alice@a.test\r\nTo: bob@b.test\r\nSubject: submitted\r\n\r\n"
            + "hello bob\r\n";

    @TempDir Path root;

    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final MaillogFormatter formatter = new MaillogFormatter();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord r) {
            lines.add(formatter.format(r));
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };
    private final List<Logger> loggers = List.of(Logger.getLogger("kkachi"), Logger.getLogger("smtpd"));

    @BeforeEach
    void captureLogs() {
        loggers.forEach(l -> l.addHandler(capture));
    }

    @AfterEach
    void releaseLogs() {
        loggers.forEach(l -> l.removeHandler(capture));
    }

    private Path aDir() {
        return root.resolve("a");
    }

    /** a.test with the submission port on (test keystore) and the given extra lines. */
    private KkachiConfig aWithSubmission(String extra) throws IOException {
        Files.createDirectories(aDir());
        Path keystore = TestTls.copyKeystoreTo(aDir());
        return fastQueue(config(aDir(), "a.test", List.of("alice"), String.join("\n",
                "smtpd_tls_keystore = " + keystore.toString().replace('\\', '/'),
                "smtpd_tls_keystore_password = " + TestTls.KEYSTORE_PASSWORD,
                extra)));
    }

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Greeting, EHLO, STARTTLS, TLS handshake, EHLO again, AUTH PLAIN (RFC 3207, RFC 4954, RFC 4616). */
    private static void loginOverTls(SmtpTestClient c, String user) {
        assertThat(c.replyCode()).isEqualTo(220);
        c.send("EHLO client.test\r\n");
        assertThat(c.readReply()).contains("STARTTLS");
        c.send("STARTTLS\r\n");
        assertThat(c.readReply()).startsWith("220 ");
        c.upgradeToTls();
        c.send("EHLO client.test\r\n");
        assertThat(c.readReply()).contains("AUTH PLAIN LOGIN");
        c.send("AUTH PLAIN " + b64("\0" + user + "\0" + RelayFixture.PASSWORD) + "\r\n");
        assertThat(c.readReply()).startsWith("235 ");
    }

    @Test
    void submittedMailArrivesAtOtherKkachi() throws IOException {
        FakeMxResolver aDns = new FakeMxResolver();
        Path bDir = root.resolve("b");
        try (Kkachi b = Kkachi.start(fastQueue(config(bDir, "b.test", List.of("bob"), "")), new FakeMxResolver());
                Kkachi a = Kkachi.start(aWithSubmission(""), aDns)) {
            aDns.route("b.test", b.smtpPort());
            assertThat(a.submissionPort()).isPresent();

            try (SmtpTestClient c = SmtpTestClient.connect(a.submissionPort().getAsInt())) {
                loginOverTls(c, "alice@a.test");
                c.send("MAIL FROM:<alice@a.test>\r\n");
                assertThat(c.replyCode()).isEqualTo(250);
                c.send("RCPT TO:<bob@b.test>\r\n");
                assertThat(c.replyCode()).isEqualTo(250);
                c.send("DATA\r\n");
                assertThat(c.replyCode()).isEqualTo(354);
                c.send(MESSAGE + ".\r\n");
                assertThat(c.readReply()).startsWith("250 ");
                c.send("QUIT\r\n");
                c.readReply();
            }

            Path bobInbox = bDir.resolve("maildir/b.test/bob/new");
            await("bob's mail on b", () -> files(bobInbox).size() == 1);
            await("a's queue to empty", () -> queueEmpty(aDir().resolve("queue")));
            String stored = Files.readString(files(bobInbox).get(0), StandardCharsets.ISO_8859_1);
            // RFC 3848: TLS + AUTH is ESMTPSA; b received it over plain ESMTP from a's queue.
            assertThat(stored).contains("by mail.a.test (Kkachi) with ESMTPSA")
                    .contains("by mail.b.test (Kkachi) with ESMTP id")
                    .endsWith("hello bob\r\n");
        }
        String address = "127.0.0.1:";
        assertThat(lines).anyMatch(l -> l.contains(" kkachi: started ") && l.contains(" submission=" + address));
        // The submission port has its own connection ids ([s1]), apart from the receiving port's [c1].
        assertThat(lines).anyMatch(l -> l.contains("smtpd[s1] auth ok: method=PLAIN, user=alice@a.test"));
        assertThat(lines).noneMatch(l -> l.contains(TestTls.KEYSTORE_PASSWORD));
    }

    @Test
    void submissionOffWithoutKeystore() throws IOException {
        try (Kkachi a = Kkachi.start(config(aDir(), "a.test", List.of("alice"), ""), new FakeMxResolver())) {
            assertThat(a.submissionPort()).isEmpty();
            assertThat(a.smtpPort()).isPositive();
        }
        assertThat(lines).anyMatch(l -> l.contains(" INFO  kkachi: submission disabled: smtpd_tls_keystore is not set"));
        assertThat(lines).anyMatch(l -> l.contains(" kkachi: started ") && l.contains(" submission=off "));
    }

    @Test
    void mtaPortUnchangedWhenSubmissionOn() throws IOException {
        // Nobody may relay through the receiving port: mynetworks is empty.
        try (Kkachi a = Kkachi.start(aWithSubmission("mynetworks ="), new FakeMxResolver())) {
            try (SmtpTestClient c = SmtpTestClient.connect(a.smtpPort())) {
                assertThat(c.replyCode()).isEqualTo(220);
                c.send("EHLO client.test\r\n");
                String ehlo = c.readReply();
                assertThat(ehlo).doesNotContain("STARTTLS").doesNotContain("AUTH");
                // Spec 7.3, 7.4: the receiving port knows neither command (v0.3 wording).
                c.send("STARTTLS\r\n");
                assertThat(c.readReply()).isEqualTo("502 5.5.1 Command not implemented\r\n");
                c.send("AUTH PLAIN " + b64("\0alice@a.test\0" + RelayFixture.PASSWORD) + "\r\n");
                assertThat(c.readReply()).isEqualTo("502 5.5.1 Command not implemented\r\n");
                c.send("MAIL FROM:<alice@a.test>\r\n");
                assertThat(c.replyCode()).isEqualTo(250);
                // RFC 5321 §3.9.2 / §7.1: still the v0.1 relay refusal.
                c.send("RCPT TO:<bob@b.test>\r\n");
                assertThat(c.readReply()).isEqualTo("554 5.7.1 <bob@b.test>: Relay access denied\r\n");
            }
            // The submission port next to it does relay, but only after login.
            try (SmtpTestClient c = SmtpTestClient.connect(a.submissionPort().getAsInt())) {
                loginOverTls(c, "alice@a.test");
                c.send("MAIL FROM:<alice@a.test>\r\n");
                assertThat(c.replyCode()).isEqualTo(250);
                c.send("RCPT TO:<bob@b.test>\r\n");
                assertThat(c.replyCode()).isEqualTo(250);
            }
        }
    }
}
