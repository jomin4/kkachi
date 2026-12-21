package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import kkachi.common.net.Cidr;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MaildirStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MAIL and RCPT rules on the submission port (RFC 4954 §6, RFC 6409 §4.3, RFC 3848; spec 7.5 to 7.7). */
class SubmissionPolicyTest {

    private static final String AUTH_REQUIRED = "530 5.7.0 Authentication required\r\n";

    @TempDir Path mailRoot;

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Greeting, EHLO, STARTTLS, TLS handshake, EHLO again (same steps as SmtpAuthTest). */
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

    private static void login(SmtpTestClient c, String user, String password) {
        c.send("AUTH PLAIN " + b64("\0" + user + "\0" + password) + "\r\n");
        assertThat(c.readReply()).startsWith("235 ");
    }

    /** TLS session logged in as alice. */
    private static void aliceSession(SmtpTestClient c) {
        tlsSession(c);
        login(c, "alice@kkachi.test", "alice-pw");
    }

    private SmtpServerFixture start() {
        return SmtpServerFixture.startSubmission(mailRoot);
    }

    @Test
    void mailBeforeAuthIs530() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).isEqualTo(AUTH_REQUIRED);
        }
    }

    @Test
    void mailBeforeTlsIs530() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).isEqualTo(AUTH_REQUIRED);
        }
    }

    @Test
    void ownSenderAccepted() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            aliceSession(c);
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.1.0 Ok\r\n");
        }
    }

    @Test
    void otherSenderIs553() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            aliceSession(c);
            c.send("MAIL FROM:<bob@kkachi.test>\r\n");
            assertThat(c.readReply()).isEqualTo(
                    "553 5.7.1 <bob@kkachi.test>: Sender address rejected: not owned by user\r\n");
            // The rejected MAIL opened no transaction.
            c.send("RCPT TO:<bob@kkachi.test>\r\n");
            assertThat(c.readReply()).startsWith("503 ");
        }
    }

    @Test
    void nullSenderAccepted() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            aliceSession(c);
            c.send("MAIL FROM:<>\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.1.0 Ok\r\n");
        }
    }

    @Test
    void senderCompareIgnoresCase() {
        try (SmtpServerFixture f = start(); SmtpTestClient c = f.connect()) {
            tlsSession(c);
            login(c, "ALICE@KKACHI.TEST", "alice-pw");
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.1.0 Ok\r\n");
        }
    }

    @Test
    void authenticatedMayRelay() {
        List<Delivery> seen = new CopyOnWriteArrayList<>();
        MailStore recording = d -> {
            seen.add(d);
            return List.of();
        };
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(
                SmtpServerFixture.defaultConfig(), recording, SmtpServerFixture.testSubmission());
                SmtpTestClient c = f.connect()) {
            aliceSession(c);
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<carol@other.test>\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.1.5 Ok\r\n");
            c.send("DATA\r\n");
            assertThat(c.readReply()).startsWith("354 ");
            c.send("Subject: hi\r\n\r\nbody\r\n.\r\n");
            assertThat(c.readReply()).startsWith("250 2.0.0 Ok: queued as ");
        }
        assertThat(seen).hasSize(1);
        Delivery d = seen.getFirst();
        assertThat(d.copies()).hasSize(1);
        assertThat(d.copies().getFirst().recipient().key()).isEqualTo("carol@other.test");
        String perRecipient = new String(d.copies().getFirst().traceHeaders(), StandardCharsets.US_ASCII);
        String shared = new String(d.sharedTraceHeaders(), StandardCharsets.US_ASCII);
        assertThat(perRecipient).contains("with ESMTPSA id ");
        assertThat(shared).contains("with ESMTPSA id ");
        // spec 7.7: the login name is not written into the header
        assertThat(perRecipient + shared).doesNotContain("alice");
    }

    @Test
    void mynetworksDoesNotBypassAuthOnSubmission() {
        SmtpConfig config = SmtpServerFixture.defaultConfig();
        try (SmtpServerFixture f = SmtpServerFixture.startSubmission(config,
                new MaildirStore(mailRoot, config.hostname()), SmtpServerFixture.testSubmission(),
                List.of(Cidr.parse("127.0.0.1/32")));
                SmtpTestClient c = f.connect()) {
            tlsSession(c);
            c.send("MAIL FROM:<s@other.test>\r\n");
            assertThat(c.readReply()).isEqualTo(AUTH_REQUIRED);
        }
    }
}
