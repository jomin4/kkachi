package kkachi.server;

import static kkachi.server.RelayFixture.await;
import static kkachi.server.RelayFixture.config;
import static kkachi.server.RelayFixture.deadPort;
import static kkachi.server.RelayFixture.fastQueue;
import static kkachi.server.RelayFixture.files;
import static kkachi.server.RelayFixture.queueEmpty;
import static kkachi.server.RelayFixture.send;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import kkachi.pop3.Pop3TestClient;
import kkachi.queue.FakeMxResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two real servers, {@code a.test} and {@code b.test}, in one JVM. Each server's fake resolver points
 * the other domain at the other server's loopback SMTP port, so mail really crosses SMTP twice.
 */
class TwoDomainRelayTest {

    /** On the wire, dot-stuffed (RFC 5321 §4.5.2). */
    private static final String MESSAGE = "From: alice@a.test\r\nTo: bob@b.test\r\nSubject: relay\r\n\r\n"
            + "hello bob\r\n..dotted line\r\n";
    /** The same message as stored. */
    private static final String CONTENT = MESSAGE.replace("\r\n..", "\r\n.");

    @TempDir Path root;

    private Path aDir() {
        return root.resolve("a");
    }

    private Path bDir() {
        return root.resolve("b");
    }

    private KkachiConfig aConfig() throws IOException {
        return fastQueue(config(aDir(), "a.test", List.of("alice"), ""));
    }

    private KkachiConfig bConfig() throws IOException {
        return fastQueue(config(bDir(), "b.test", List.of("bob"), ""));
    }

    private Path bobInbox() {
        return bDir().resolve("maildir/b.test/bob/new");
    }

    private Path aliceInbox() {
        return aDir().resolve("maildir/a.test/alice/new");
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void aliceToBob() throws IOException {
        FakeMxResolver aDns = new FakeMxResolver();
        FakeMxResolver bDns = new FakeMxResolver();
        try (Kkachi b = Kkachi.start(bConfig(), bDns); Kkachi a = Kkachi.start(aConfig(), aDns)) {
            aDns.route("b.test", b.smtpPort());
            bDns.route("a.test", a.smtpPort());

            send(a.smtpPort(), "alice@a.test", "bob@b.test", MESSAGE);

            await("bob's mail on b", () -> files(bobInbox()).size() == 1);
            await("a's queue to empty", () -> queueEmpty(aDir().resolve("queue")));
            try (Pop3TestClient c = Pop3TestClient.connect(b.pop3Port())) {
                assertThat(c.readLine()).startsWith("+OK");
                c.send("USER bob@b.test\r\n");
                assertThat(c.readLine()).startsWith("+OK");
                c.send("PASS " + RelayFixture.PASSWORD + "\r\n");
                assertThat(c.readLine()).isEqualTo("+OK 1 messages");
                c.send("RETR 1\r\n");
                assertThat(c.readLine()).isEqualTo("+OK message follows");
                String got = new String(c.readMultilineBytes(), StandardCharsets.ISO_8859_1);
                String unstuffed = got.substring(0, got.length() - 3).replace("\r\n..", "\r\n.");
                assertThat(unstuffed).startsWith("Return-Path: <alice@a.test>\r\n").endsWith(CONTENT);
                // One Received: from a (with "for", single recipient) and one from b.
                assertThat(count(unstuffed, "Received: ")).isEqualTo(2);
                assertThat(unstuffed).contains("by mail.a.test (Kkachi)").contains("by mail.b.test (Kkachi)");
            }
        }
    }

    @Test
    void unknownUserBouncesToSender() throws IOException {
        // Spec 10: capture queue log lines and render them exactly as the server's log does.
        MaillogFormatter formatter = new MaillogFormatter();
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord r) {
                lines.add(formatter.format(r));
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        List<Logger> loggers = List.of(Logger.getLogger("qmgr"), Logger.getLogger("smtp"), Logger.getLogger("bounce"));
        loggers.forEach(l -> l.addHandler(capture));
        FakeMxResolver aDns = new FakeMxResolver();
        FakeMxResolver bDns = new FakeMxResolver();
        String id;
        try (Kkachi b = Kkachi.start(bConfig(), bDns); Kkachi a = Kkachi.start(aConfig(), aDns)) {
            aDns.route("b.test", b.smtpPort());
            bDns.route("a.test", a.smtpPort());

            id = send(a.smtpPort(), "alice@a.test", "nobody@b.test", MESSAGE);

            await("the bounce in alice's mailbox", () -> files(aliceInbox()).size() == 1);
            String dsn = Files.readString(files(aliceInbox()).get(0), StandardCharsets.ISO_8859_1);
            assertThat(dsn).startsWith("Return-Path: <>\r\n")
                    .contains("Final-Recipient: rfc822; nobody@b.test")
                    .contains("Status: 5.1.1");
            await("a's queue to empty", () -> queueEmpty(aDir().resolve("queue")));
            await("the removed line", () -> lines.stream().anyMatch(l -> l.contains(" qmgr: " + id + ": removed")));
        } finally {
            loggers.forEach(l -> l.removeHandler(capture));
        }
        assertThat(lines).anyMatch(l -> l.contains(" INFO  qmgr: " + id + ": from=<alice@a.test>, size="));
        assertThat(lines).anyMatch(l -> l.contains(" INFO  smtp: " + id + ": to=<nobody@b.test>, relay=")
                && l.contains("status=bounced (host 127.0.0.1 said: 550 "));
        assertThat(lines).anyMatch(l -> l.contains(" INFO  bounce: " + id + ": sender non-delivery notification: "));
        assertThat(lines).anyMatch(l -> l.contains(" INFO  qmgr: recovered=0 tmp_removed=0 orphans_removed=0"));
        // No line glues the logger name to the text (qmgr6B24...).
        assertThat(lines).allMatch(l -> l.matches("(?s)\\S+ \\S+\\s+(qmgr|smtp|bounce): .*"));
    }

    @Test
    void deferredThenDelivered() throws IOException {
        FakeMxResolver aDns = new FakeMxResolver().route("b.test", deadPort());
        try (Kkachi a = Kkachi.start(aConfig(), aDns)) {
            send(a.smtpPort(), "alice@a.test", "bob@b.test", MESSAGE);

            await("the envelope in deferred/", () -> files(aDir().resolve("queue/deferred")).size() == 1);

            try (Kkachi b = Kkachi.start(bConfig(), new FakeMxResolver())) {
                aDns.route("b.test", b.smtpPort());
                await("bob's mail on b", () -> files(bobInbox()).size() == 1);
                await("a's queue to empty", () -> queueEmpty(aDir().resolve("queue")));
            }
        }
        assertThat(files(aliceInbox())).isEmpty(); // no bounce
    }

    @Test
    void restartDeliversQueuedMail() throws IOException {
        KkachiConfig aConfig = aConfig();
        try (Kkachi a = Kkachi.start(aConfig, new FakeMxResolver().route("b.test", deadPort()))) {
            send(a.smtpPort(), "alice@a.test", "bob@b.test", MESSAGE);
            await("the envelope in deferred/", () -> files(aDir().resolve("queue/deferred")).size() == 1);
        }
        assertThat(files(aDir().resolve("queue/body"))).hasSize(1); // still queued after close

        try (Kkachi b = Kkachi.start(bConfig(), new FakeMxResolver());
                Kkachi a = Kkachi.start(aConfig, new FakeMxResolver().route("b.test", b.smtpPort()))) {
            await("bob's mail on b", () -> files(bobInbox()).size() == 1);
            await("a's queue to empty", () -> queueEmpty(aDir().resolve("queue")));
            assertThat(a.smtpPort()).isPositive();
        }
    }

    @Test
    void bounceToUnknownLocalSenderIsDropped() throws IOException {
        List<String> logs = new CopyOnWriteArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord r) {
                logs.add(r.getLoggerName() + r.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger smtpd = Logger.getLogger("smtpd");
        smtpd.addHandler(capture);
        FakeMxResolver aDns = new FakeMxResolver();
        try (Kkachi b = Kkachi.start(bConfig(), new FakeMxResolver()); Kkachi a = Kkachi.start(aConfig(), aDns)) {
            aDns.route("b.test", b.smtpPort());

            // Anyone in mynetworks may use any local address as the sender, even one with no mailbox.
            String id = send(a.smtpPort(), "ghost@a.test", "nobody@b.test", MESSAGE);

            await("the bounce to be dropped", () -> logs.stream().anyMatch(
                    m -> m.startsWith("smtpd: ") && m.endsWith("dropping mail for unknown local user <ghost@a.test>")));
            await("a's queue to empty", () -> queueEmpty(aDir().resolve("queue")));
            assertThat(id).isNotBlank();
        } finally {
            smtpd.removeHandler(capture);
        }
        // Review focus 3: no mailbox appears for the unknown sender and nothing is retried.
        assertThat(aDir().resolve("maildir/a.test/ghost")).doesNotExist();
        assertThat(queueEmpty(aDir().resolve("queue"))).isTrue();
    }
}
