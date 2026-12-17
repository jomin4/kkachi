package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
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
                "smtpd_port = 0",
                "mail_root = " + slashes(d.resolve("maildir")),
                "users_file = " + slashes(d.resolve("users")),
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
}
