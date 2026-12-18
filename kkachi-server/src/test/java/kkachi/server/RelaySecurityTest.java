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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import kkachi.queue.FakeMxResolver;
import kkachi.smtp.SmtpTestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The open-relay gate on a real server (spec 6.3, 7.1) and the no-body-in-logs rule (spec 10). */
class RelaySecurityTest {

    @TempDir Path root;

    /** Sends EHLO, MAIL FROM and one RCPT TO, and returns the RCPT reply. */
    private static String rcptReply(int port, String rcpt) {
        try (SmtpTestClient c = SmtpTestClient.connect(port)) {
            c.readReply();
            c.send("EHLO client.test\r\n");
            c.readReply();
            c.send("MAIL FROM:<alice@a.test>\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("RCPT TO:<" + rcpt + ">\r\n");
            String reply = c.readReply();
            c.send("QUIT\r\n");
            c.readReply();
            return reply;
        }
    }

    @Test
    void emptyMynetworksDeniesRelay() throws IOException {
        KkachiConfig cfg = config(root, "a.test", List.of("alice"), "mynetworks =");
        try (Kkachi a = Kkachi.start(cfg, new FakeMxResolver())) {
            // RFC 5321 §3.9.2 / §7.1: v0.1 wording, unchanged.
            assertThat(rcptReply(a.smtpPort(), "bob@b.test"))
                    .isEqualTo("554 5.7.1 <bob@b.test>: Relay access denied\r\n");
            assertThat(rcptReply(a.smtpPort(), "alice@a.test")).startsWith("250 ");
        }
    }

    @Test
    void defaultMynetworksTrustsLoopback() throws IOException {
        KkachiConfig cfg = config(root, "a.test", List.of("alice"), "");
        try (Kkachi a = Kkachi.start(cfg, new FakeMxResolver())) {
            assertThat(rcptReply(a.smtpPort(), "bob@b.test")).startsWith("250 2.1.5");
        }
    }

    @Test
    void bodyNeverReachesTheLog() throws IOException {
        String marker = "KKACHI-BODY-MARKER-7f3a91";
        List<String> lines = new CopyOnWriteArrayList<>();
        SimpleFormatter format = new SimpleFormatter();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord r) {
                lines.add(format.format(r));
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        capture.setLevel(Level.ALL);
        // Strong references keep the loggers (and the levels set on them) alive during the test.
        List<Logger> loggers = new ArrayList<>();
        List<Level> saved = new ArrayList<>();
        for (String name : List.of("kkachi", "smtpd", "pop3d", "maildir", "local", "qmgr", "smtp", "bounce", "dns")) {
            Logger l = Logger.getLogger(name);
            loggers.add(l);
            saved.add(l.getLevel());
            l.setLevel(Level.ALL);
        }
        Logger rootLogger = Logger.getLogger("");
        rootLogger.addHandler(capture);
        try {
            KkachiConfig cfg = fastQueue(config(root, "a.test", List.of("alice"), ""));
            // b.test has no MX in the fake resolver: the remote copy bounces back to alice (5.1.2).
            try (Kkachi a = Kkachi.start(cfg, new FakeMxResolver())) {
                try (SmtpTestClient c = SmtpTestClient.connect(a.smtpPort())) {
                    c.readReply();
                    c.send("EHLO client.test\r\n");
                    c.readReply();
                    c.send("MAIL FROM:<alice@a.test>\r\n");
                    assertThat(c.replyCode()).isEqualTo(250);
                    c.send("RCPT TO:<alice@a.test>\r\n");
                    assertThat(c.replyCode()).isEqualTo(250);
                    c.send("RCPT TO:<bob@b.test>\r\n");
                    assertThat(c.replyCode()).isEqualTo(250);
                    c.send("DATA\r\n");
                    assertThat(c.replyCode()).isEqualTo(354);
                    c.send("Subject: secret\r\n\r\n" + marker + "\r\n.\r\n");
                    assertThat(c.replyCode()).isEqualTo(250);
                    c.send("QUIT\r\n");
                    c.readReply();
                }
                Path inbox = root.resolve("maildir/a.test/alice/new");
                await("the copy and the bounce", () -> files(inbox).size() == 2);
                await("the queue to empty", () -> queueEmpty(root.resolve("queue")));
                String all = "";
                for (Path p : files(inbox)) {
                    all += Files.readString(p, StandardCharsets.ISO_8859_1);
                }
                assertThat(all).contains(marker).contains("Status: 5.1.2");
            }
        } finally {
            rootLogger.removeHandler(capture);
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).setLevel(saved.get(i));
            }
        }
        assertThat(lines).isNotEmpty().noneMatch(l -> l.contains(marker));
    }
}
