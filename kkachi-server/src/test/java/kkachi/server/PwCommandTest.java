package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import kkachi.common.PasswdFileUserDirectory;
import kkachi.common.PasswordHash;
import org.junit.jupiter.api.Test;

class PwCommandTest {

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private int run(String stdin) {
        return Main.pw(null,
                new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    @Test
    void printsHashForStdinPassword() {
        int code = run("alice-pw\r\n");

        assertThat(code).isZero();
        String[] lines = outBytes.toString(StandardCharsets.UTF_8).split("\r?\n");
        assertThat(lines).hasSize(1);
        assertThat(PasswordHash.parse(lines[0]).matches("alice-pw".toCharArray())).isTrue();
    }

    @Test
    void nonAsciiPasswordIsRejected() {
        int code = run("pässword\n");

        assertThat(code).isEqualTo(1);
        assertThat(outBytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).contains("printable ASCII");
    }

    @Test
    void emptyStdinFails() {
        int code = run("");

        assertThat(code).isEqualTo(1);
        assertThat(outBytes.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void exampleUsersFileWorks() throws IOException {
        Path users = Path.of(System.getProperty("kkachi.rootDir"), "config", "users");
        PasswdFileUserDirectory directory = PasswdFileUserDirectory.load(users);

        assertThat(directory.authenticate("alice@kkachi.test", "alice-pw".toCharArray())).isPresent();
        assertThat(directory.authenticate("bob@kkachi.test", "bob-pw".toCharArray())).isPresent();
        assertThat(directory.authenticate("postmaster@kkachi.test", "".toCharArray())).isEmpty();
        assertThat(Files.readString(users)).doesNotContain("alice-pw").doesNotContain("bob-pw");
    }
}
