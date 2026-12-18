package kkachi.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import kkachi.common.MailAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MaildirStoreTest {

    private static final byte[] MESSAGE = ascii("Subject: hi\r\n\r\nbody\r\n");

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static MaildirStore store(Path root) {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1734420000, 482_913_000), ZoneOffset.UTC);
        return new MaildirStore(root, new MaildirNames(clock, 5124, "mail.kkachi.test"));
    }

    private static RecipientCopy copy(String local, String domain, String trace) {
        return new RecipientCopy(new MailAddress(local, domain), ascii(trace));
    }

    private static Delivery delivery(String reversePath, RecipientCopy... copies) {
        return new Delivery(reversePath, List.of(copies), MESSAGE, "c1", "Q1", new byte[0], BodyType.SEVEN_BIT);
    }

    private static List<Path> list(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    @Test
    void deliversWithReturnPathAndTraceHeaders(@TempDir Path root) throws Exception {
        List<Path> paths = store(root).deliver(
                delivery("s@other.test", copy("alice", "kkachi.test", "Received: x\r\n")));

        assertThat(paths).hasSize(1);
        Path file = paths.get(0);
        Path userDir = root.resolve("kkachi.test").resolve("alice");
        assertThat(file.getParent()).isEqualTo(userDir.resolve("new"));
        byte[] expected = ascii("Return-Path: <s@other.test>\r\nReceived: x\r\nSubject: hi\r\n\r\nbody\r\n");
        assertThat(Files.readAllBytes(file)).isEqualTo(expected);
        assertThat(file.getFileName().toString()).endsWith(",S=" + expected.length);
        assertThat(list(userDir.resolve("tmp"))).isEmpty();
        assertThat(userDir.resolve("cur")).isDirectory();
    }

    @Test
    void nullSenderWritesEmptyReturnPath(@TempDir Path root) throws Exception {
        List<Path> paths = store(root).deliver(
                delivery("", copy("alice", "kkachi.test", "Received: x\r\n")));

        byte[] content = Files.readAllBytes(paths.get(0));
        assertThat(content).isEqualTo(ascii("Return-Path: <>\r\nReceived: x\r\nSubject: hi\r\n\r\nbody\r\n"));
    }

    @Test
    void lowercasesFolderNames(@TempDir Path root) throws Exception {
        List<Path> paths = store(root).deliver(
                delivery("s@other.test", copy("Alice", "Kkachi.TEST", "Received: x\r\n")));

        assertThat(paths.get(0).getParent()).isEqualTo(root.resolve("kkachi.test").resolve("alice").resolve("new"));
    }

    @Test
    void deliversOneCopyPerRecipient(@TempDir Path root) throws Exception {
        List<Path> paths = store(root).deliver(delivery("s@other.test",
                copy("alice", "kkachi.test", "Received: for alice\r\n"),
                copy("bob", "kkachi.test", "Received: for bob\r\n")));

        assertThat(paths).hasSize(2);
        assertThat(paths.get(0).getParent()).isEqualTo(root.resolve("kkachi.test/alice/new"));
        assertThat(paths.get(1).getParent()).isEqualTo(root.resolve("kkachi.test/bob/new"));
        assertThat(Files.readAllBytes(paths.get(0))).isEqualTo(
                ascii("Return-Path: <s@other.test>\r\nReceived: for alice\r\nSubject: hi\r\n\r\nbody\r\n"));
        assertThat(Files.readAllBytes(paths.get(1))).isEqualTo(
                ascii("Return-Path: <s@other.test>\r\nReceived: for bob\r\nSubject: hi\r\n\r\nbody\r\n"));
    }

    @Test
    void failureForOneRecipientLeavesNoCopies(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("kkachi.test"));
        Files.writeString(root.resolve("kkachi.test").resolve("bob"), "not a directory");

        assertThatThrownBy(() -> store(root).deliver(delivery("s@other.test",
                copy("alice", "kkachi.test", "Received: a\r\n"),
                copy("bob", "kkachi.test", "Received: b\r\n"))))
                .isInstanceOf(MailStoreException.class);

        Path alice = root.resolve("kkachi.test").resolve("alice");
        assertThat(list(alice.resolve("new"))).isEmpty();
        assertThat(list(alice.resolve("tmp"))).isEmpty();
    }

    @Test
    void existingFileInNewIsNeverOverwritten(@TempDir Path root) throws Exception {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1734420000, 482_913_000), ZoneOffset.UTC);
        RecipientCopy alice = copy("alice", "kkachi.test", "Received: x\r\n");
        long size = ascii("Return-Path: <s@other.test>\r\n").length
                + alice.traceHeaders().length + MESSAGE.length;
        String taken = new MaildirNames(clock, 5124, "mail.kkachi.test").next(size);
        Path newDir = root.resolve("kkachi.test/alice/new");
        Files.createDirectories(newDir);
        Files.writeString(newDir.resolve(taken), "old message");

        List<Path> paths = new MaildirStore(root, new MaildirNames(clock, 5124, "mail.kkachi.test"))
                .deliver(delivery("s@other.test", alice));

        assertThat(Files.readString(newDir.resolve(taken))).isEqualTo("old message");
        assertThat(paths.get(0).getFileName().toString()).isNotEqualTo(taken);
        assertThat(Files.readAllBytes(paths.get(0))).startsWith(ascii("Return-Path: <s@other.test>"));
        assertThat(list(root.resolve("kkachi.test/alice/tmp"))).isEmpty();
    }

    private static final Clock FIXED = Clock.fixed(Instant.ofEpochSecond(1734420000, 482_913_000), ZoneOffset.UTC);

    @Test
    void failedFsyncOfNewDirectoryFailsTheDelivery(@TempDir Path root) throws Exception {
        MaildirStore failing = new MaildirStore(root, new MaildirNames(FIXED, 5124, "mail.kkachi.test"),
                dir -> {
                    if (dir.getFileName().toString().equals("new")) {
                        throw new IOException("fsync failed");
                    }
                });

        assertThatThrownBy(() -> failing.deliver(delivery("s@other.test",
                copy("alice", "kkachi.test", "Received: x\r\n"))))
                .isInstanceOf(MailStoreException.class)
                .hasMessageContaining("fsync failed");

        Path alice = root.resolve("kkachi.test").resolve("alice");
        assertThat(list(alice.resolve("new"))).isEmpty();
        assertThat(list(alice.resolve("tmp"))).isEmpty();
    }

    @Test
    void newlyCreatedDirectoriesHaveTheirParentsSynced(@TempDir Path root) throws Exception {
        List<Path> synced = new ArrayList<>();
        MaildirStore store = new MaildirStore(root, new MaildirNames(FIXED, 5124, "mail.kkachi.test"),
                synced::add);
        Path domain = root.resolve("kkachi.test");
        Path user = domain.resolve("alice");

        store.deliver(delivery("s@other.test", copy("alice", "kkachi.test", "Received: x\r\n")));
        // domain and user dir are new (parents: root, domain); tmp, new, cur are new (parent: user)
        assertThat(synced).contains(root, domain, user, user.resolve("new"));

        synced.clear();
        store.deliver(delivery("s@other.test", copy("alice", "kkachi.test", "Received: x\r\n")));
        // nothing new was created: only the rename into new/ is synced
        assertThat(synced).containsExactly(user.resolve("new"));
    }
}
