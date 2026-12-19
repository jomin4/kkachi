package kkachi.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import kkachi.common.MailAddress;
import kkachi.queue.QueueStore.Prepared;
import kkachi.store.BodyType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QueueStoreTest {
    @TempDir Path root;
    QueueStore store;

    @BeforeEach
    void setUp() {
        store = new QueueStore(root);
    }

    private static Envelope envelope(String id, Instant arrival) throws Exception {
        return new Envelope(id, "a@a.test", arrival, 5, BodyType.SEVEN_BIT, 0, arrival,
                List.of(RecipientState.pending(MailAddress.parse("b@b.test"))));
    }

    private static Envelope envelope(String id) throws Exception {
        return envelope(id, Instant.parse("2026-12-18T00:00:00Z"));
    }

    private static final byte[] BODY = "hello".getBytes(StandardCharsets.UTF_8);

    private long count(String dir) throws IOException {
        try (Stream<Path> s = Files.list(root.resolve(dir))) {
            return s.count();
        }
    }

    private void enqueue(String id) throws Exception {
        Prepared p = store.prepare(envelope(id), BODY);
        p.commit();
    }

    @Test
    void prepareThenCommitShowsInIncoming() throws Exception {
        Prepared p = store.prepare(envelope("Q1"), BODY);
        assertThat(store.list(QueueFolder.INCOMING)).isEmpty();
        p.commit();
        assertThat(store.list(QueueFolder.INCOMING)).containsExactly(envelope("Q1"));
        assertThat(store.readBody("Q1")).isEqualTo(BODY);
        assertThat(count("tmp")).isZero();
    }

    @Test
    void rollbackLeavesNothing() throws Exception {
        store.prepare(envelope("Q1"), BODY).rollback();
        assertThat(count("tmp")).isZero();
        assertThat(count("body")).isZero();
        assertThat(count("incoming")).isZero();
    }

    @Test
    void duplicateQueueIdIsRefused() throws Exception {
        enqueue("Q1");
        assertThatThrownBy(() -> store.prepare(envelope("Q1"), "other".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(store.readBody("Q1")).isEqualTo(BODY);
        assertThat(store.list(QueueFolder.INCOMING)).hasSize(1);
        assertThat(count("tmp")).isZero();
    }

    @Test
    void duplicateOfPreparedButUncommittedIsRefusedAndKeepsTmp() throws Exception {
        Prepared first = store.prepare(envelope("Q1"), BODY);
        assertThatThrownBy(() -> store.prepare(envelope("Q1"), BODY))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(count("tmp")).isEqualTo(2);
        first.commit();
        assertThat(store.readBody("Q1")).isEqualTo(BODY);
    }

    @Test
    void moveAndUpdate() throws Exception {
        enqueue("Q1");
        store.move("Q1", QueueFolder.INCOMING, QueueFolder.ACTIVE);
        assertThat(store.list(QueueFolder.INCOMING)).isEmpty();
        Envelope changed = store.list(QueueFolder.ACTIVE).get(0).with(
                List.of(RecipientState.pending(MailAddress.parse("b@b.test"))), 3, Instant.parse("2026-12-19T00:00:00Z"));
        store.update(changed, QueueFolder.ACTIVE);
        store.move("Q1", QueueFolder.ACTIVE, QueueFolder.DEFERRED);
        assertThat(store.list(QueueFolder.DEFERRED)).containsExactly(changed);
        assertThat(store.list(QueueFolder.ACTIVE)).isEmpty();
        assertThat(count("tmp")).isZero();
    }

    @Test
    void listIsOrderedByArrival() throws Exception {
        store.prepare(envelope("Q2", Instant.parse("2026-12-18T00:00:02Z")), BODY).commit();
        store.prepare(envelope("Q1", Instant.parse("2026-12-18T00:00:01Z")), BODY).commit();
        assertThat(store.list(QueueFolder.INCOMING)).extracting(Envelope::queueId).containsExactly("Q1", "Q2");
    }

    @Test
    void recoverMovesActiveBackToIncoming() throws Exception {
        enqueue("Q1");
        store.move("Q1", QueueFolder.INCOMING, QueueFolder.ACTIVE);
        Files.writeString(root.resolve("tmp/junk.msg"), "x");
        Files.writeString(root.resolve("body/ORPHAN.msg"), "x");
        RecoveryReport report = store.recover();
        assertThat(report).isEqualTo(new RecoveryReport(1, 1, 1));
        assertThat(store.list(QueueFolder.INCOMING)).hasSize(1);
        assertThat(store.list(QueueFolder.ACTIVE)).isEmpty();
        assertThat(count("tmp")).isZero();
        assertThat(root.resolve("body/ORPHAN.msg")).doesNotExist();
        assertThat(root.resolve("body/Q1.msg")).exists();
    }

    @Test
    void deleteRemovesEnvelopeThenBody() throws Exception {
        enqueue("Q1");
        store.delete("Q1", QueueFolder.INCOMING);
        assertThat(count("incoming")).isZero();
        assertThat(count("body")).isZero();
    }

    @Test
    void unreadableEnvelopeIsSkipped() throws Exception {
        enqueue("Q1");
        Files.writeString(root.resolve("incoming/BAD.env"), "garbage\n");
        assertThat(store.list(QueueFolder.INCOMING)).extracting(Envelope::queueId).containsExactly("Q1");
    }

    @Test
    void envelopeWhoseIdDoesNotMatchFileNameIsSkipped() throws Exception {
        enqueue("Q1");
        Files.copy(root.resolve("incoming/Q1.env"), root.resolve("incoming/Q2.env"));
        assertThat(store.list(QueueFolder.INCOMING)).extracting(Envelope::queueId).containsExactly("Q1");
    }

    @Test
    void rejectsPathLikeQueueId() throws Exception {
        for (String bad : List.of("../x", "", "a/b", "a.b", "a\\b")) {
            assertThatThrownBy(() -> store.prepare(envelope(bad), BODY)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.move(bad, QueueFolder.INCOMING, QueueFolder.ACTIVE))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.update(envelope(bad), QueueFolder.ACTIVE))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.readBody(bad)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.delete(bad, QueueFolder.ACTIVE))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void commitFailureLeavesNothingQueued() throws Exception {
        Prepared p = store.prepare(envelope("Q1"), BODY);
        // Make the envelope move fail: a non-empty directory sits at the target.
        Path target = root.resolve("incoming/Q1.env");
        Files.createDirectory(target);
        Files.writeString(target.resolve("x"), "x");
        assertThatThrownBy(p::commit).isInstanceOf(IOException.class);
        assertThat(root.resolve("body/Q1.msg")).doesNotExist();
        assertThat(store.list(QueueFolder.INCOMING)).isEmpty();
    }
}
