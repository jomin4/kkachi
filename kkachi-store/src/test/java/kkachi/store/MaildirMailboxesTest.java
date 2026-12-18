package kkachi.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import kkachi.common.MailAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MaildirMailboxesTest {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final MailAddress ALICE = new MailAddress("Alice", "KKACHI.test");

    @TempDir
    Path root;

    private Path box() {
        return root.resolve("kkachi.test").resolve("alice");
    }

    private Path put(String dir, String name, String content) throws IOException {
        Path d = box().resolve(dir);
        Files.createDirectories(d);
        Path f = d.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void defaultSeparatorMatchesOs() {
        assertThat(MaildirMailboxes.defaultInfoSeparator()).isEqualTo(WINDOWS ? ';' : ':');
    }

    @Test
    void openMovesNewToCurWithEmptyInfoSemicolon() throws Exception {
        openMovesNewToCurWithEmptyInfo(';');
    }

    @Test
    void openMovesNewToCurWithEmptyInfoColon() throws Exception {
        assumeFalse(WINDOWS, "':' is not valid in NTFS file names");
        openMovesNewToCurWithEmptyInfo(':');
    }

    private void openMovesNewToCurWithEmptyInfo(char sep) throws Exception {
        put("new", "1734420000.M1P1Q1.h,S=5", "hello");
        put("cur", "1734410000.M1P1Q7.h,S=3" + sep + "2,", "abc");
        try (Mailbox mb = new MaildirMailboxes(root, sep).open(ALICE)) {
            assertThat(names(box().resolve("new"))).isEmpty();
            assertThat(names(box().resolve("cur")))
                    .containsExactly("1734410000.M1P1Q7.h,S=3" + sep + "2,", "1734420000.M1P1Q1.h,S=5" + sep + "2,");
            assertThat(mb.movedToCur()).isEqualTo(1);
            assertThat(mb.messages()).extracting(MailboxMessage::uidl)
                    .containsExactly("1734410000.M1P1Q7.h,S=3", "1734420000.M1P1Q1.h,S=5");
            assertThat(mb.messages()).extracting(MailboxMessage::size).containsExactly(3L, 5L);
            try (InputStream in = mb.openContent(mb.messages().get(1))) {
                assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
            }
        }
    }

    @Test
    void missingMailboxIsEmpty() throws Exception {
        Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE);
        assertThat(mb.messages()).isEmpty();
        assertThat(mb.movedToCur()).isZero();
        assertThat(mb.commit(List.of())).isZero();
        assertThat(Files.exists(root.resolve("kkachi.test"))).isFalse();
    }

    @Test
    void secondOpenIsLockedUntilClose() throws Exception {
        MaildirMailboxes store = new MaildirMailboxes(root, ';');
        Mailbox first = store.open(ALICE);
        assertThatThrownBy(() -> store.open(ALICE)).isInstanceOf(MailboxLockedException.class);
        assertThatThrownBy(() -> store.open(new MailAddress("alice", "kkachi.test")))
                .isInstanceOf(MailboxLockedException.class);
        first.close();
        first.close(); // safe to repeat
        Mailbox second = store.open(ALICE);
        second.commit(List.of());
        second.close(); // no-op after commit, must not release a lock someone else holds
        Mailbox third = store.open(ALICE);
        assertThatThrownBy(() -> store.open(ALICE)).isInstanceOf(MailboxLockedException.class);
        third.close();
    }

    @Test
    void closeAfterCommitDoesNotReleaseNewLock() throws Exception {
        MaildirMailboxes store = new MaildirMailboxes(root, ';');
        Mailbox first = store.open(ALICE);
        first.commit(List.of());
        Mailbox second = store.open(ALICE);
        first.close();
        assertThatThrownBy(() -> store.open(ALICE)).isInstanceOf(MailboxLockedException.class);
        second.close();
    }

    @Test
    void closeDeletesNothing() throws Exception {
        Path f = put("cur", "1.M1P1Q1.h,S=1;2,", "x");
        try (Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE)) {
            assertThat(mb.messages()).hasSize(1);
        }
        assertThat(f).exists();
    }

    @Test
    void commitDeletesOnlyGiven() throws Exception {
        Path a = put("cur", "1.M1P1Q1.h,S=1;2,", "x");
        Path b = put("cur", "2.M1P1Q1.h,S=1;2,", "y");
        Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE);
        assertThat(mb.commit(List.of(mb.messages().get(0)))).isZero();
        assertThat(a).doesNotExist();
        assertThat(b).exists();
    }

    @Test
    void commitTreatsAlreadyMissingFileAsDeleted() throws Exception {
        Path a = put("cur", "1.M1P1Q1.h,S=1;2,", "x");
        Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE);
        Files.delete(a);
        assertThat(mb.commit(mb.messages())).isZero();
    }

    @Test
    void commitCountsNotRemovedAndReleasesLock() throws Exception {
        // Deletion is forced to fail the same way on every OS: the file is replaced by a
        // non-empty directory of the same name, so Files.delete throws DirectoryNotEmptyException.
        Path a = put("cur", "1.M1P1Q1.h,S=1;2,", "x");
        Path b = put("cur", "2.M1P1Q1.h,S=1;2,", "y");
        MaildirMailboxes store = new MaildirMailboxes(root, ';');
        Mailbox mb = store.open(ALICE);
        Files.delete(a);
        Files.createDirectory(a);
        Files.writeString(a.resolve("child"), "z");
        assertThat(mb.commit(mb.messages())).isEqualTo(1);
        assertThat(b).doesNotExist(); // the rest is still deleted
        store.open(ALICE).close(); // lock was released
    }

    @Test
    void existingCurNameIsNotOverwritten() throws Exception {
        Path inNew = put("new", "1.M1P1Q1.h,S=3", "new");
        Path inCur = put("cur", "1.M1P1Q1.h,S=3;2,", "cur");
        try (Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE)) {
            assertThat(inNew).exists();
            assertThat(Files.readString(inCur)).isEqualTo("cur");
            assertThat(mb.movedToCur()).isZero();
            assertThat(mb.messages()).hasSize(2);
            assertThat(mb.messages()).extracting(MailboxMessage::path).contains(inNew, inCur);
        }
    }

    @Test
    void hiddenFilesAndDirectoriesAreSkipped() throws Exception {
        put("new", ".hidden", "x");
        put("cur", ".other", "x");
        Files.createDirectories(box().resolve("cur").resolve("subdir"));
        put("tmp", "1.M1P1Q1.h", "x");
        put("cur", "1.M1P1Q2.h,S=1;2,", "x");
        try (Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE)) {
            assertThat(mb.messages()).hasSize(1);
            assertThat(mb.movedToCur()).isZero();
            assertThat(box().resolve("new").resolve(".hidden")).exists();
        }
    }

    @Test
    void fileWithoutSizeUsesActualSize() throws Exception {
        put("cur", "handmade", "12345678");
        try (Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE)) {
            assertThat(mb.messages()).extracting(MailboxMessage::size).containsExactly(8L);
            assertThat(mb.messages().get(0).uidl()).isEqualTo("handmade");
        }
    }

    private static String sha40(String text) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(d).substring(0, 40);
    }

    @Test
    void newAndCurCopiesGetDistinctUidls() throws Exception {
        put("new", "1.M1P1Q1.h,S=3", "new");
        put("cur", "1.M1P1Q1.h,S=3;2,", "cur");
        try (Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE)) {
            assertThat(mb.messages()).hasSize(2);
            assertThat(mb.messages().get(0).uidl()).isEqualTo("1.M1P1Q1.h,S=3");
            assertThat(mb.messages().get(1).uidl()).isEqualTo(sha40("cur/1.M1P1Q1.h,S=3;2,"));
            assertThat(mb.messages()).extracting(MailboxMessage::uidl).doesNotHaveDuplicates();
        }
    }

    @Test
    void curCopiesWithDifferentFlagsGetDistinctUidls() throws Exception {
        put("cur", "1.M1P1Q1.h,S=3;2,", "a");
        put("cur", "1.M1P1Q1.h,S=3;2,S", "b");
        try (Mailbox mb = new MaildirMailboxes(root, ';').open(ALICE)) {
            assertThat(mb.messages()).hasSize(2);
            assertThat(mb.messages().get(0).uidl()).isEqualTo("1.M1P1Q1.h,S=3");
            assertThat(mb.messages().get(1).uidl()).isEqualTo(sha40("cur/1.M1P1Q1.h,S=3;2,S"));
            assertThat(mb.messages()).extracting(MailboxMessage::uidl).doesNotHaveDuplicates();
        }
    }
}
