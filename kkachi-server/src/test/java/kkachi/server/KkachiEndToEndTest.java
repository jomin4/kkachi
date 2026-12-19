package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import kkachi.common.ConfigException;
import kkachi.common.PasswordHash;
import kkachi.pop3.Pop3TestClient;
import kkachi.smtp.SmtpTestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KkachiEndToEndTest {

    private static String slashes(Path p) {
        return p.toString().replace('\\', '/');
    }

    private static KkachiConfig config(Path d, String users, String extra) throws IOException {
        Files.writeString(d.resolve("users"), users, StandardCharsets.UTF_8);
        Files.writeString(d.resolve("kkachi.conf"), String.join("\n",
                "myhostname = mail.kkachi.test",
                "mydestination = kkachi.test",
                extra.contains("smtpd_port") ? "" : "smtpd_port = 0",
                extra.contains("pop3_port") ? "" : "pop3_port = 0",
                "mail_root = " + slashes(d.resolve("maildir")),
                "users_file = " + slashes(d.resolve("users")),
                "queue_directory = " + slashes(d.resolve("queue")),
                extra), StandardCharsets.UTF_8);
        return KkachiConfig.load(d.resolve("kkachi.conf"));
    }

    private static final String USERS = "alice@kkachi.test:\nbob@kkachi.test:\npostmaster@kkachi.test:\n";

    @Test
    void receivesAndStoresMail(@TempDir Path d) throws IOException {
        try (Kkachi kkachi = Kkachi.start(config(d, USERS, "")); SmtpTestClient c = SmtpTestClient.connect(kkachi.smtpPort())) {
            assertThat(c.replyCode()).isEqualTo(220);
            c.send("EHLO client.test\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("MAIL FROM:<s@other.test>\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("RCPT TO:<alice@kkachi.test>\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("DATA\r\n");
            assertThat(c.replyCode()).isEqualTo(354);
            c.send("Subject: hi\r\n\r\nhello\r\n.\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
        }
        Path inbox = d.resolve("maildir/kkachi.test/alice/new");
        try (Stream<Path> files = Files.list(inbox)) {
            List<Path> list = files.toList();
            assertThat(list).hasSize(1);
            String text = Files.readString(list.get(0), StandardCharsets.ISO_8859_1);
            assertThat(text).contains("Return-Path:").contains("Received:");
        }
    }

    @Test
    void refusesToStartWithoutPostmaster(@TempDir Path d) throws IOException {
        KkachiConfig cfg = config(d, "alice@kkachi.test:\n", "");
        assertThatThrownBy(() -> Kkachi.start(cfg)).isInstanceOf(ConfigException.class);
    }

    @Test
    void recipientLimitFromConfigIsEnforced(@TempDir Path d) throws IOException {
        try (Kkachi kkachi = Kkachi.start(config(d, USERS, "smtpd_recipient_limit = 1"));
                SmtpTestClient c = SmtpTestClient.connect(kkachi.smtpPort())) {
            c.readReply();
            c.send("EHLO client.test\r\n");
            c.readReply();
            c.send("MAIL FROM:<s@other.test>\r\n");
            c.readReply();
            c.send("RCPT TO:<alice@kkachi.test>\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("RCPT TO:<bob@kkachi.test>\r\n");
            assertThat(c.replyCode()).isEqualTo(452);
        }
    }

    @Test
    void closeIsIdempotentAndReleasesAwaitClose(@TempDir Path d) throws Exception {
        Kkachi kkachi = Kkachi.start(config(d, USERS, ""));
        kkachi.close();
        kkachi.close();
        kkachi.awaitClose();
    }

    @Test
    void closeLogsStoppedOnce(@TempDir Path d) throws Exception {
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
        Logger logger = Logger.getLogger("kkachi");
        logger.addHandler(capture);
        try {
            Kkachi kkachi = Kkachi.start(config(d, USERS, ""));
            kkachi.close();
            kkachi.close();
            kkachi.awaitClose();
        } finally {
            logger.removeHandler(capture);
        }
        assertThat(messages).filteredOn(m -> m.equals(": stopped")).hasSize(1);
    }

    private static final String HASHED = "alice@kkachi.test:" + PasswordHash.create("secret".toCharArray())
            + "\nbob@kkachi.test:\npostmaster@kkachi.test:\n";

    private static KkachiConfig popConfig(Path d, String extra) throws IOException {
        return config(d, HASHED, extra);
    }

    private static void smtpDeliver(int port, String body) {
        try (SmtpTestClient c = SmtpTestClient.connect(port)) {
            c.readReply();
            c.send("EHLO client.test\r\n");
            c.readReply();
            c.send("MAIL FROM:<s@other.test>\r\n");
            c.readReply();
            c.send("RCPT TO:<alice@kkachi.test>\r\n");
            c.readReply();
            c.send("DATA\r\n");
            c.readReply();
            c.send(body + ".\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
        }
    }

    private static String popLogin(Pop3TestClient c) {
        assertThat(c.readLine()).startsWith("+OK");
        c.send("USER alice@kkachi.test\r\n");
        assertThat(c.readLine()).startsWith("+OK");
        c.send("PASS secret\r\n");
        return c.readLine();
    }

    private static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    @Test
    void smtpThenPop3RoundTrip(@TempDir Path d) throws IOException {
        try (Kkachi kkachi = Kkachi.start(popConfig(d, ""))) {
            smtpDeliver(kkachi.smtpPort(), "Subject: hi\r\n\r\nhello\r\n..dot\r\n");
            Path stored = files(d.resolve("maildir/kkachi.test/alice/new")).get(0);
            byte[] original = Files.readAllBytes(stored);
            try (Pop3TestClient c = Pop3TestClient.connect(kkachi.pop3Port())) {
                assertThat(popLogin(c)).isEqualTo("+OK 1 messages");
                c.send("RETR 1\r\n");
                assertThat(c.readLine()).isEqualTo("+OK message follows");
                String got = new String(c.readMultilineBytes(), StandardCharsets.ISO_8859_1);
                assertThat(got).startsWith("Return-Path:").contains("Received:")
                        .contains("\r\n\r\nhello\r\n..dot\r\n").endsWith("\r\n.\r\n");
                // dot-unstuffed, the payload is the stored file byte for byte
                String unstuffed = got.substring(0, got.length() - 3).replace("\r\n..", "\r\n.");
                assertThat(unstuffed.getBytes(StandardCharsets.ISO_8859_1)).isEqualTo(original);
            }
        }
    }

    @Test
    void deliveryDuringPop3SessionStaysInNew(@TempDir Path d) throws IOException {
        try (Kkachi kkachi = Kkachi.start(popConfig(d, ""))) {
            try (Pop3TestClient c = Pop3TestClient.connect(kkachi.pop3Port())) {
                assertThat(popLogin(c)).isEqualTo("+OK 0 messages");
                smtpDeliver(kkachi.smtpPort(), "Subject: late\r\n\r\nbody\r\n");
                c.send("STAT\r\n");
                assertThat(c.readLine()).isEqualTo("+OK 0 0");
                c.send("QUIT\r\n");
                assertThat(c.readLine()).isEqualTo("+OK bye");
            }
            Path box = d.resolve("maildir/kkachi.test/alice");
            assertThat(files(box.resolve("new"))).hasSize(1);
            try (Pop3TestClient c = Pop3TestClient.connect(kkachi.pop3Port())) {
                assertThat(popLogin(c)).isEqualTo("+OK 1 messages");
            }
            assertThat(files(box.resolve("new"))).isEmpty();
            assertThat(files(box.resolve("cur"))).hasSize(1);
        }
    }

    @Test
    void startupLogShowsPop3(@TempDir Path d) throws IOException {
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
        Logger logger = Logger.getLogger("kkachi");
        logger.addHandler(capture);
        try (Kkachi kkachi = Kkachi.start(popConfig(d, ""))) {
            assertThat(messages).anyMatch(m -> m.contains("pop3=127.0.0.1:" + kkachi.pop3Port()));
        } finally {
            logger.removeHandler(capture);
        }
    }

    @Test
    void pop3BindFailureStopsBoth(@TempDir Path d) throws IOException {
        int smtpPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            smtpPort = probe.getLocalPort();
        }
        try (ServerSocket busy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            KkachiConfig cfg = config(d, HASHED, "pop3_port = " + busy.getLocalPort() + "\nsmtpd_port = " + smtpPort);
            assertThatThrownBy(() -> Kkachi.start(cfg)).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> new Socket(InetAddress.getLoopbackAddress(), smtpPort).close())
                .isInstanceOf(IOException.class);
    }
}
