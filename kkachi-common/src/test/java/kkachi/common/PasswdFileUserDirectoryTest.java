package kkachi.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PasswdFileUserDirectoryTest {

    private static Path write(Path dir, String content) throws IOException {
        Path file = dir.resolve("users");
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    @Test
    void loadsUsersAndIgnoresComments(@TempDir Path d) throws Exception {
        Path file = write(d, "# c\n\nalice@kkachi.test:\nbob@kkachi.test:secret\n");

        PasswdFileUserDirectory dir = PasswdFileUserDirectory.load(file);

        assertThat(dir.users()).hasSize(2);
        assertThat(dir.exists(MailAddress.parse("ALICE@kkachi.test"))).isTrue();
        assertThat(dir.exists(MailAddress.parse("carol@kkachi.test"))).isFalse();
    }

    @Test
    void keepsFileOrder(@TempDir Path d) throws Exception {
        Path file = write(d, "bob@kkachi.test:\nalice@kkachi.test:\n");

        List<String> keys = PasswdFileUserDirectory.load(file).users().stream()
                .map(MailAddress::key).toList();

        assertThat(keys).containsExactly("bob@kkachi.test", "alice@kkachi.test");
    }

    @Test
    void loadsCrlfBomAndTrailingSpaces(@TempDir Path d) throws Exception {
        Path file = write(d, "\uFEFFalice@kkachi.test:  \r\nbob@kkachi.test:\r\n");

        PasswdFileUserDirectory dir = PasswdFileUserDirectory.load(file);

        assertThat(dir.users()).hasSize(2);
        assertThat(dir.exists(MailAddress.parse("alice@kkachi.test"))).isTrue();
        assertThat(dir.exists(MailAddress.parse("bob@kkachi.test"))).isTrue();
    }

    @Test
    void rejectsLineWithoutColon(@TempDir Path d) throws Exception {
        Path file = write(d, "alice@kkachi.test\n");

        assertThatThrownBy(() -> PasswdFileUserDirectory.load(file))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(":1:");
    }

    @Test
    void rejectsInvalidAddress(@TempDir Path d) throws Exception {
        Path file = write(d, "not-an-address:\n");

        assertThatThrownBy(() -> PasswdFileUserDirectory.load(file))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("users:1:");
    }

    @Test
    void rejectsDuplicate(@TempDir Path d) throws Exception {
        Path file = write(d, "alice@kkachi.test:\nALICE@kkachi.test:\n");

        assertThatThrownBy(() -> PasswdFileUserDirectory.load(file))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(":2:");
    }
}
