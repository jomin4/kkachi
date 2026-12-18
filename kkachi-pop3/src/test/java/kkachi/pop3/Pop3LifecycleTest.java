package kkachi.pop3;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pop3LifecycleTest {

    @TempDir
    Path dir;

    private Pop3ServerFixture start(Pop3Config config) {
        return Pop3ServerFixture.start(dir.resolve("mail"), Pop3ServerFixture.writeUsers(dir),
                config);
    }

    private static void login(Pop3TestClient c) {
        c.readLine();
        c.send("USER alice@kkachi.test\r\n");
        c.readLine();
        c.send("PASS alice-pw\r\n");
        assertThat(c.readLine()).isEqualTo("+OK 0 messages");
    }

    @Test
    void idleTimeout() {
        Pop3Config config = new Pop3Config(InetAddress.getLoopbackAddress(), 0,
                Duration.ofMillis(300), Duration.ZERO, 3);
        try (Pop3ServerFixture fixture = start(config); Pop3TestClient c = fixture.connect()) {
            c.readLine();
            assertThat(c.readLine()).isEqualTo("-ERR autologout: idle too long");
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void shutdownSendsSysTemp() {
        Pop3ServerFixture fixture = start(Pop3ServerFixture.fastConfig());
        try (Pop3TestClient c = fixture.connect()) {
            login(c);
            fixture.close();
            assertThat(c.readLine()).isEqualTo("-ERR [SYS/TEMP] server shutting down");
        } finally {
            fixture.close();
        }
    }

    @Test
    void lockReleasedAfterDisconnect() throws InterruptedException {
        try (Pop3ServerFixture fixture = start(Pop3ServerFixture.fastConfig())) {
            Pop3TestClient first = fixture.connect();
            login(first);
            first.close(); // no QUIT
            long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
            String reply;
            do {
                try (Pop3TestClient c = fixture.connect()) {
                    c.readLine();
                    c.send("USER alice@kkachi.test\r\n");
                    c.readLine();
                    c.send("PASS alice-pw\r\n");
                    reply = c.readLine();
                }
                if (!reply.startsWith("+OK")) {
                    Thread.sleep(50);
                }
            } while (!reply.startsWith("+OK") && System.nanoTime() < deadline);
            assertThat(reply).isEqualTo("+OK 0 messages");
        }
    }
}
