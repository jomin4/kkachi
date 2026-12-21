package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Open-relay prevention over real sockets (spec section 11): no foreign recipient is ever accepted. */
class OpenRelayTest {

    @TempDir Path mailRoot;

    private SmtpServerFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = SmtpServerFixture.start(mailRoot);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    private SmtpTestClient greeted() {
        SmtpTestClient c = fixture.connect();
        c.readReply();
        c.send("EHLO c.test\r\n");
        c.readReply();
        return c;
    }

    /** Every vector is rejected with the exact reply the server gives (prefix = code + enhanced code). */
    static Stream<Arguments> rejectedRecipients() {
        return Stream.of(
                // brief vectors
                Arguments.of("<victim@other.test>", "554 5.7.1 "),
                Arguments.of("<VICTIM@OTHER.TEST>", "554 5.7.1 "),
                Arguments.of("<victim%other.test@kkachi.test>", "550 5.1.1 "),
                Arguments.of("<other.test!victim@kkachi.test>", "550 5.1.1 "),
                Arguments.of("<@kkachi.test:victim@other.test>", "554 5.7.1 "),
                Arguments.of("<victim@other.test.>", "501 5.1.3 "),
                Arguments.of("<victim@kkachi.test.other.test>", "554 5.7.1 "),
                Arguments.of("<\"victim@other.test\"@kkachi.test>", "501 5.1.3 "),
                // controller vectors
                Arguments.of("<a@other.test>@kkachi.test", "555 5.5.4 "),
                Arguments.of("<alice@kkachi.test.>", "501 5.1.3 "),
                Arguments.of("<\"a b\"@kkachi.test>", "501 5.1.3 "),
                Arguments.of("<@a.test:@b.test:alice@other.test>", "501 5.1.3 "),
                Arguments.of("<alice@kkachi.test>\t<bob@other.test>", "555 5.5.4 "),
                Arguments.of("<a@b@kkachi.test>", "501 5.1.3 "),
                Arguments.of("<@relay.test alice@other.test>", "501 5.1.3 "),
                Arguments.of("<alice@mail.kkachi.test>", "554 5.7.1 "),
                Arguments.of("<ALICE@OTHER.TEST>", "554 5.7.1 "),
                Arguments.of("<user%other.test@kkachi.test>", "550 5.1.1 "),
                Arguments.of("<user!other.test@kkachi.test>", "550 5.1.1 "));
    }

    @ParameterizedTest
    @MethodSource("rejectedRecipients")
    void foreignRecipientNeverAccepted(String path, String expectedPrefix) throws IOException {
        try (SmtpTestClient c = greeted()) {
            c.send("MAIL FROM:<s@other.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");

            c.send("RCPT TO:" + path + "\r\n");
            String reply = c.readReply();
            assertThat(reply).startsWith(expectedPrefix);
            assertThat(reply).doesNotStartWith("2");

            // No accepted recipient, so DATA must be refused and nothing may be stored.
            c.send("DATA\r\n");
            assertThat(c.readReply()).startsWith("503 5.5.1 Error: need RCPT command");
            c.send("QUIT\r\n");
            c.readReply();
        }
        assertNothingStored();
    }

    @Test
    void barePostmasterGoesToLocalDomain() throws IOException {
        try (SmtpTestClient c = greeted()) {
            c.send("MAIL FROM:<s@other.test>\r\n");
            c.readReply();
            c.send("RCPT TO:<postmaster>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("DATA\r\n");
            assertThat(c.replyCode()).isEqualTo(354);
            c.send("Subject: hi\r\n\r\nhello\r\n.\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("QUIT\r\n");
            c.readReply();
        }
        try (Stream<Path> files = Files.list(mailRoot.resolve("kkachi.test/postmaster/new"))) {
            assertThat(files.toList()).hasSize(1);
        }
        assertThat(mailRoot.resolve("other.test")).doesNotExist();
    }

    @Test
    void foreignRecipientInMixedTransactionIsNotStored() throws IOException {
        try (SmtpTestClient c = greeted()) {
            c.send("MAIL FROM:<s@other.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<victim@other.test>\r\n");
            assertThat(c.readReply()).startsWith("554 5.7.1 ");
            c.send("DATA\r\n");
            assertThat(c.replyCode()).isEqualTo(354);
            c.send("Subject: hi\r\n\r\nhello\r\n.\r\n");
            assertThat(c.readReply()).startsWith("250 ");
        }
        try (Stream<Path> files = Files.list(mailRoot.resolve("kkachi.test/alice/new"))) {
            assertThat(files.toList()).hasSize(1);
        }
        assertThat(mailRoot.resolve("other.test")).doesNotExist();
    }

    @Test
    void nullSenderCannotRelay() throws IOException {
        try (SmtpTestClient c = greeted()) {
            c.send("MAIL FROM:<>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<victim@other.test>\r\n");
            assertThat(c.readReply()).startsWith("554 5.7.1 <victim@other.test>: Relay access denied");
            c.send("DATA\r\n");
            assertThat(c.readReply()).startsWith("503 ");
            c.send("QUIT\r\n");
            c.readReply();
        }
        assertNothingStored();
    }

    @Test
    void authOnMtaPortIsNotImplementedAndGrantsNoRelay() throws IOException {
        // v0.4 spec section 7.6: the MTA port has no AUTH, so a valid login changes nothing
        String alicePlain = Base64.getEncoder().encodeToString(
                "\0alice@kkachi.test\0alice-pw".getBytes(StandardCharsets.UTF_8));
        try (SmtpTestClient c = greeted()) {
            c.send("AUTH PLAIN " + alicePlain + "\r\n");
            assertThat(c.readReply()).isEqualTo("502 5.5.1 Command not implemented\r\n");
            c.send("MAIL FROM:<alice@kkachi.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<victim@other.test>\r\n");
            assertThat(c.readReply()).startsWith("554 5.7.1 <victim@other.test>: Relay access denied");
            c.send("QUIT\r\n");
            c.readReply();
        }
        assertNothingStored();
    }

    /** Walks the whole mail root: a rejected recipient must leave no regular file anywhere. */
    private void assertNothingStored() throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(mailRoot)) {
            files = walk.filter(Files::isRegularFile).toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        assertThat(files).isEmpty();
    }
}
