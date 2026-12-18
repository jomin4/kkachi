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
        Path file = write(d, "# c\n\nalice@kkachi.test:\nbob@kkachi.test:\n");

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

    private static String hash(String password) {
        return PasswordHash.create(password.toCharArray());
    }

    @Test
    void authenticatesWithCorrectPassword(@TempDir Path d) throws Exception {
        PasswdFileUserDirectory dir = PasswdFileUserDirectory.load(
                write(d, "alice@kkachi.test:" + hash("pw1") + "\n"));

        assertThat(dir.authenticate("alice@kkachi.test", "pw1".toCharArray()))
                .contains(MailAddress.parse("alice@kkachi.test"));
    }

    @Test
    void loginIsCaseInsensitiveLikeSmtp(@TempDir Path d) throws Exception {
        PasswdFileUserDirectory dir = PasswdFileUserDirectory.load(
                write(d, "alice@kkachi.test:" + hash("pw1") + "\n"));

        assertThat(dir.authenticate("Alice@KKACHI.test", "pw1".toCharArray()))
                .contains(MailAddress.parse("alice@kkachi.test"));
    }

    @Test
    void failsForWrongPasswordUnknownUserEmptyFieldAndBadSyntax(@TempDir Path d) throws Exception {
        PasswdFileUserDirectory dir = PasswdFileUserDirectory.load(write(d,
                "alice@kkachi.test:" + hash("pw1") + "\npostmaster@kkachi.test:\n"));

        assertThat(dir.authenticate("alice@kkachi.test", "wrong".toCharArray())).isEmpty();
        assertThat(dir.authenticate("nobody@kkachi.test", "pw1".toCharArray())).isEmpty();
        assertThat(dir.authenticate("postmaster@kkachi.test", "".toCharArray())).isEmpty();
        assertThat(dir.authenticate("not an address", "pw1".toCharArray())).isEmpty();
    }

    @Test
    void v01UsersFileStillLoads(@TempDir Path d) throws Exception {
        PasswdFileUserDirectory dir = PasswdFileUserDirectory.load(
                write(d, "alice@kkachi.test:\nbob@kkachi.test:  \n"));

        assertThat(dir.users()).hasSize(2);
        assertThat(dir.exists(MailAddress.parse("BOB@kkachi.test"))).isTrue();
    }

    @Test
    void rejectsMalformedPasswordFieldWithoutLeakingIt(@TempDir Path d) throws Exception {
        Path file = write(d, "bob@kkachi.test:{PLAIN}hunter2\n");

        assertThatThrownBy(() -> PasswdFileUserDirectory.load(file))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("users:1: invalid password field")
                .satisfies(e -> assertThat(e.toString()).doesNotContain("hunter2"));
    }
}
