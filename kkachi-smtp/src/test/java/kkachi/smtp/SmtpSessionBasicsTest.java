package kkachi.smtp;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SmtpSessionBasicsTest {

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

    @Test
    void greets() {
        try (SmtpTestClient c = fixture.connect()) {
            assertThat(c.readReply()).isEqualTo("220 mail.kkachi.test ESMTP Kkachi\r\n");
        }
    }

    @Test
    void ehloListsExtensions() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            assertThat(c.readReply())
                    .isEqualTo("250-mail.kkachi.test\r\n250-SIZE 10240000\r\n250-8BITMIME\r\n"
                            + "250 ENHANCEDSTATUSCODES\r\n");
        }
    }

    @Test
    void heloAnswersWithHostname() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("HELO c.test\r\n");
            assertThat(c.readReply()).isEqualTo("250 mail.kkachi.test\r\n");
        }
    }

    @Test
    void heloWithoutArgument() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("HELO\r\n");
            assertThat(c.readReply()).startsWith("501 5.5.4");
        }
    }

    @Test
    void ehloWithoutArgument() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("EHLO\r\n");
            assertThat(c.readReply()).startsWith("501 5.5.4");
        }
    }

    @Test
    void ehloArgumentWithControlCharacterIsRejected() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("EHLO a\tb\r\n");
            assertThat(c.readReply()).startsWith("501 5.5.4");
            c.send("EHLO a b\r\n");
            assertThat(c.readReply()).startsWith("501 5.5.4");
        }
    }

    @Test
    void noopRsetQuit() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("NOOP\r\n");
            assertThat(c.readReply()).isEqualTo("250 2.0.0 Ok\r\n");
            c.send("RSET\r\n");
            assertThat(c.readReply()).startsWith("250 2.0.0");
            c.send("QUIT\r\n");
            assertThat(c.readReply()).isEqualTo("221 2.0.0 Bye\r\n");
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void vrfyDoesNotRevealUsers() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("VRFY alice\r\n");
            assertThat(c.replyCode()).isEqualTo(252);
        }
    }

    @Test
    void helpAnswers214() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("HELP\r\n");
            assertThat(c.replyCode()).isEqualTo(214);
        }
    }

    @Test
    void notImplementedCommands() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            for (String cmd : new String[] {"EXPN", "STARTTLS", "AUTH PLAIN x", "BDAT 1", "ETRN x"}) {
                c.send(cmd + "\r\n");
                assertThat(c.readReply()).as(cmd).startsWith("502 5.5.1");
            }
        }
    }

    @Test
    void unknownCommand() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("FOO\r\n");
            assertThat(c.readReply()).startsWith("500 5.5.2");
        }
    }

    @Test
    void unknownCommandIsNotEchoed() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("FOOBAR secret\r\n");
            assertThat(c.readReply()).doesNotContain("FOOBAR").doesNotContain("secret");
        }
    }

    @Test
    void lineTooLong() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("NOOP " + "x".repeat(600) + "\r\n");
            assertThat(c.readReply()).startsWith("500 5.5.2");
            c.send("NOOP\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
        }
    }

    @Test
    void commandsAreCaseInsensitive() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("noop\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
        }
    }

    @Test
    void acceptsBareLfCommands() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("NOOP\n");
            assertThat(c.replyCode()).isEqualTo(250);
        }
    }

    @Test
    void timesOut() {
        SmtpConfig config = SmtpServerFixture.defaultConfig();
        SmtpConfig shortTimeout = new SmtpConfig(config.hostname(), config.bindAddress(), 0,
                config.messageSizeLimit(), Duration.ofMillis(300), config.defaultDomain());
        try (SmtpServerFixture f = SmtpServerFixture.start(mailRoot, shortTimeout);
                SmtpTestClient c = f.connect()) {
            c.readReply();
            assertThat(c.readReply())
                    .isEqualTo("421 4.4.2 mail.kkachi.test Error: timeout exceeded\r\n");
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void shutdownSends421() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            fixture.server().close();
            assertThat(c.readReply()).startsWith("421 4.3.2");
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void closeIsIdempotent() {
        fixture.server().close();
        fixture.server().close();
    }

    @Test
    void pipelinedCommandsAnsweredInOrder() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("NOOP\r\nRSET\r\nNOOP\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            assertThat(c.replyCode()).isEqualTo(250);
            assertThat(c.replyCode()).isEqualTo(250);
        }
    }

    @Test
    void servesClientsConcurrently() {
        try (SmtpTestClient a = fixture.connect()) {
            a.readReply();
            try (SmtpTestClient b = fixture.connect()) {
                assertThat(b.replyCode()).isEqualTo(220);
            }
        }
    }

    @Test
    void closeDoesNotHangOnClientThatNeverReads() throws InterruptedException {
        try (SmtpTestClient c = fixture.connect()) {
            Thread sender = Thread.ofVirtual().start(() -> {
                try {
                    // about 1.5 million replies (18 MB) outgrow any loopback socket buffers
                    c.send("NOOP\r\n".repeat(10_000));
                    for (int i = 0; i < 150; i++) {
                        c.send("NOOP\r\n".repeat(10_000));
                    }
                } catch (RuntimeException e) {
                    // connection closed by the server shutdown: fine
                }
            });
            Thread.sleep(3000); // let the server's send buffer fill up
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> fixture.server().close());
        }
    }

    @Test
    void controlCharactersInCommandAreEscapedInLog() {
        List<String> messages = new CopyOnWriteArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord r) {
                messages.add(r.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger smtpd = Logger.getLogger("smtpd");
        smtpd.addHandler(capture);
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            c.send("NOOP\r\u001b[2J\r\n");
            assertThat(c.readReply()).startsWith("500 5.5.2");
        } finally {
            smtpd.removeHandler(capture);
        }
        assertThat(messages).anySatisfy(m -> assertThat(m).endsWith("< NOOP\\x0d\\x1b[2J"));
        assertThat(messages).allSatisfy(m -> assertThat(m).doesNotContain("\r", "\u001b"));
    }
}
