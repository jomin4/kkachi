package kkachi.pop3;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pop3SecurityTest {

    private static final String FAILED = "-ERR [AUTH] Authentication failed";

    @TempDir
    Path dir;

    private Pop3ServerFixture fixture;

    @AfterEach
    void tearDown() {
        if (fixture != null) {
            fixture.close();
        }
    }

    private void start(Pop3Config config) {
        fixture = Pop3ServerFixture.start(dir.resolve("mail"),
                Pop3ServerFixture.writeUsers(dir), config);
    }

    private static String pass(Pop3TestClient c, String user, String password) {
        c.send("USER " + user + "\r\n");
        c.readLine();
        c.send("PASS " + password + "\r\n");
        return c.readLine();
    }

    @Test
    void allFailuresLookTheSame() {
        start(Pop3ServerFixture.fastConfig());
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            assertThat(pass(c, "alice@kkachi.test", "wrong")).isEqualTo(FAILED);
            assertThat(pass(c, "nobody@kkachi.test", "alice-pw")).isEqualTo(FAILED);
            assertThat(pass(c, "postmaster@kkachi.test", "")).isEqualTo(FAILED);
        }
    }

    @Test
    void failureDelayIsApplied() {
        start(new Pop3Config(InetAddress.getLoopbackAddress(), 0, Duration.ofSeconds(5),
                Duration.ofMillis(500), 3));
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("USER alice@kkachi.test\r\n");
            c.readLine();
            long start = System.nanoTime();
            c.send("PASS wrong\r\n");
            assertThat(c.readLine()).isEqualTo(FAILED);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(
                    Duration.ofMillis(500));
        }
    }

    @Test
    void closesAfterThreeFailures() {
        start(Pop3ServerFixture.fastConfig());
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            assertThat(pass(c, "alice@kkachi.test", "x1")).isEqualTo(FAILED);
            assertThat(pass(c, "alice@kkachi.test", "x2")).isEqualTo(FAILED);
            c.send("CAPA\r\n"); // still open after the second failure
            assertThat(c.readLine()).startsWith("+OK");
            c.readMultiline();
            assertThat(pass(c, "alice@kkachi.test", "x3")).isEqualTo(FAILED);
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void failedPassRequiresUserAgain() {
        start(Pop3ServerFixture.fastConfig());
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            assertThat(pass(c, "alice@kkachi.test", "wrong")).isEqualTo(FAILED);
            c.send("PASS alice-pw\r\n");
            assertThat(c.readLine()).startsWith("-ERR").isNotEqualTo(FAILED);
        }
    }

    @Test
    void secondSessionIsInUse() {
        start(Pop3ServerFixture.fastConfig());
        try (Pop3TestClient first = fixture.connect(); Pop3TestClient second = fixture.connect()) {
            first.readLine();
            second.readLine();
            assertThat(pass(first, "alice@kkachi.test", "alice-pw")).isEqualTo("+OK 0 messages");
            String busy = "-ERR [IN-USE] Mailbox is locked by another session";
            // more than maxAuthFailures attempts: IN-USE is not counted as a failure
            for (int i = 0; i < 4; i++) {
                assertThat(pass(second, "alice@kkachi.test", "alice-pw")).isEqualTo(busy);
            }
            first.send("QUIT\r\n");
            assertThat(first.readLine()).isEqualTo("+OK bye");
            assertThat(first.isClosedByServer()).isTrue();
            assertThat(pass(second, "alice@kkachi.test", "alice-pw")).isEqualTo("+OK 0 messages");
        }
    }

    @Test
    void passwordNeverLogged() {
        List<String> messages = new CopyOnWriteArrayList<>();
        SimpleFormatter formatter = new SimpleFormatter();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(formatter.formatMessage(record));
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger log = Logger.getLogger("pop3d");
        log.addHandler(handler);
        try {
            start(Pop3ServerFixture.fastConfig());
            try (Pop3TestClient c = fixture.connect()) {
                c.readLine();
                pass(c, "alice@kkachi.test", "secret-wrong-pw");
                pass(c, "alice@kkachi.test", "alice-pw");
                c.send("QUIT\r\n");
                c.readLine();
                assertThat(c.isClosedByServer()).isTrue();
            }
            fixture.close(); // waits for the session, so every record has been published
        } finally {
            log.removeHandler(handler);
        }
        assertThat(messages).noneMatch(m -> m.contains("alice-pw"))
                .noneMatch(m -> m.contains("secret-wrong-pw"))
                .noneMatch(m -> m.contains("{PBKDF2"));
        assertThat(messages).anyMatch(m -> m.endsWith("< PASS ****"));
    }

    @Test
    void passVariantsAreMaskedInLog() {
        List<String> messages = new CopyOnWriteArrayList<>();
        SimpleFormatter formatter = new SimpleFormatter();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(formatter.formatMessage(record));
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger log = Logger.getLogger("pop3d");
        log.addHandler(handler);
        try {
            start(Pop3ServerFixture.fastConfig());
            try (Pop3TestClient c = fixture.connect()) {
                c.readLine();
                c.send("pass\tsecret-tab\r\n");
                c.readLine();
                c.send(" PASS secret-lead\r\n");
                c.readLine();
                c.send("PASS\r\n");
                c.readLine();
            }
            fixture.close();
        } finally {
            log.removeHandler(handler);
        }
        assertThat(messages).noneMatch(m -> m.contains("secret-tab"))
                .noneMatch(m -> m.contains("secret-lead"));
        assertThat(messages.stream().filter(m -> m.endsWith("< PASS ****")).count())
                .isEqualTo(3);
    }
}
