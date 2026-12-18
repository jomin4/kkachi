package kkachi.pop3;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import kkachi.common.PasswordHash;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pop3AuthorizationTest {

    @TempDir
    Path dir;

    private Pop3ServerFixture fixture;

    @BeforeEach
    void setUp() {
        String spacey = "spacey@kkachi.test:" + PasswordHash.create("a b c".toCharArray()) + "\n";
        Path users = Pop3ServerFixture.writeUsers(dir, spacey);
        fixture = Pop3ServerFixture.start(dir.resolve("mail"), users);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    void greets() {
        try (Pop3TestClient c = fixture.connect()) {
            assertThat(c.readLine()).isEqualTo("+OK Kkachi POP3 ready");
        }
    }

    @Test
    void capa() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("CAPA\r\n");
            assertThat(c.readLine()).startsWith("+OK");
            assertThat(c.readMultiline())
                    .containsExactly("USER", "UIDL", "RESP-CODES", "AUTH-RESP-CODE");
        }
    }

    @Test
    void loginSucceeds() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("USER alice@kkachi.test\r\n");
            assertThat(c.readLine()).startsWith("+OK");
            c.send("PASS alice-pw\r\n");
            assertThat(c.readLine()).isEqualTo("+OK 0 messages");
        }
    }

    @Test
    void mixedCaseUserLogsIn() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("USER Alice@KKACHI.test\r\n");
            assertThat(c.readLine()).startsWith("+OK");
            c.send("PASS alice-pw\r\n");
            assertThat(c.readLine()).isEqualTo("+OK 0 messages");
        }
    }

    @Test
    void passWithSpaces() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("USER spacey@kkachi.test\r\n");
            c.readLine();
            c.send("PASS a b c\r\n");
            assertThat(c.readLine()).isEqualTo("+OK 0 messages");
        }
    }

    @Test
    void passWithoutUser() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("PASS alice-pw\r\n");
            assertThat(c.readLine()).startsWith("-ERR");
        }
    }

    @Test
    void commandsNotAllowedBeforeLogin() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            for (String command : new String[] {"STAT", "LIST", "RETR 1", "DELE 1"}) {
                c.send(command + "\r\n");
                assertThat(c.readLine()).as(command).startsWith("-ERR");
            }
        }
    }

    @Test
    void quitInAuthorization() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("QUIT\r\n");
            assertThat(c.readLine()).isEqualTo("+OK bye");
            assertThat(c.isClosedByServer()).isTrue();
        }
    }

    @Test
    void lineTooLong() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("A".repeat(254) + "\r\n"); // 256 bytes with the line end
            assertThat(c.readLine()).isEqualTo("-ERR line too long");
            c.send("NOOP\r\n");
            // still in AUTHORIZATION, where NOOP is not valid, and the connection is open
            assertThat(c.readLine()).startsWith("-ERR");
        }
    }

    @Test
    void caseInsensitiveCommands() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("user alice@kkachi.test\r\n");
            assertThat(c.readLine()).startsWith("+OK");
            c.send("pass alice-pw\r\n");
            assertThat(c.readLine()).isEqualTo("+OK 0 messages");
        }
    }

    @Test
    void bareLfAccepted() {
        try (Pop3TestClient c = fixture.connect()) {
            c.readLine();
            c.send("USER alice@kkachi.test\n");
            assertThat(c.readLine()).startsWith("+OK");
        }
    }
}
