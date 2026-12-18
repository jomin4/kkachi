package kkachi.server;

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
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.common.QueueIds;
import kkachi.common.UserDirectory;
import kkachi.queue.Envelope;
import kkachi.queue.QueueFolder;
import kkachi.queue.QueueStore;
import kkachi.queue.RecipientState;
import kkachi.store.BodyType;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import kkachi.store.MaildirStore;
import kkachi.store.RecipientCopy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoutingStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-19T01:02:03Z");
    private static final String MESSAGE = "From: alice@a.test\r\nSubject: hi\r\n\r\nbody\r\n";
    private static final String SHARED = "Received: from client.test ([127.0.0.1])\r\n"
            + "\tby mail.a.test (Kkachi) with ESMTP id Q; Sat, 19 Dec 2026 10:02:03 +0900\r\n";

    @TempDir Path root;
    Path mailRoot;
    Path queueRoot;
    QueueStore queue;
    MaildirStore maildir;
    AtomicInteger queued = new AtomicInteger();
    UserDirectory users = a -> Set.of("alice@a.test", "postmaster@a.test").contains(a.key());
    List<String> warnings = new CopyOnWriteArrayList<>();
    Handler capture = new Handler() {
        @Override
        public void publish(LogRecord r) {
            warnings.add(r.getLevel() + " " + r.getLoggerName() + r.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };

    @BeforeEach
    void setUp() {
        mailRoot = root.resolve("maildir");
        queueRoot = root.resolve("queue");
        queue = new QueueStore(queueRoot);
        maildir = new MaildirStore(mailRoot, "mail.a.test");
        Logger.getLogger("smtpd").addHandler(capture);
    }

    @AfterEach
    void tearDown() {
        Logger.getLogger("smtpd").removeHandler(capture);
    }

    private RoutingStore routing(MailStore local) {
        return new RoutingStore(Set.of("A.test"), users, local, queue, queued::incrementAndGet,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static String trace(String rcpt) {
        return "Received: from client.test ([127.0.0.1])\r\n\tby mail.a.test (Kkachi) with ESMTP id Q\r\n"
                + "\tfor <" + rcpt + ">; Sat, 19 Dec 2026 10:02:03 +0900\r\n";
    }

    private static Delivery delivery(String id, String... rcpts) throws AddressSyntaxException {
        List<RecipientCopy> copies = new ArrayList<>();
        for (String r : rcpts) {
            copies.add(new RecipientCopy(MailAddress.parse(r), trace(r).getBytes(StandardCharsets.US_ASCII)));
        }
        return new Delivery("sender@a.test", copies, MESSAGE.getBytes(StandardCharsets.US_ASCII), "c1", id,
                SHARED.getBytes(StandardCharsets.US_ASCII), BodyType.EIGHT_BIT_MIME);
    }

    private static List<Path> files(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    private static MailAddress addr(String s) throws AddressSyntaxException {
        return MailAddress.parse(s);
    }

    @Test
    void splitsLocalAndRemote() throws Exception {
        String id = QueueIds.next();

        List<Path> stored = routing(maildir).deliver(delivery(id, "alice@a.test", "bob@b.test", "carol@c.test"));

        List<Path> inbox = files(mailRoot.resolve("a.test/alice/new"));
        assertThat(inbox).hasSize(1);
        assertThat(stored).containsExactlyElementsOf(inbox);
        assertThat(Files.readString(inbox.get(0), StandardCharsets.US_ASCII))
                .contains(trace("alice@a.test")).endsWith(MESSAGE);

        List<Envelope> envs = queue.list(QueueFolder.INCOMING);
        assertThat(envs).hasSize(1);
        Envelope e = envs.get(0);
        byte[] body = queue.readBody(id);
        assertThat(e.queueId()).isEqualTo(id);
        assertThat(e.sender()).isEqualTo("sender@a.test");
        assertThat(e.arrival()).isEqualTo(NOW);
        assertThat(e.nextAttempt()).isEqualTo(NOW);
        assertThat(e.attempts()).isZero();
        assertThat(e.body()).isEqualTo(BodyType.EIGHT_BIT_MIME);
        assertThat(e.size()).isEqualTo(body.length);
        assertThat(e.recipients()).containsExactly(
                RecipientState.pending(addr("bob@b.test")), RecipientState.pending(addr("carol@c.test")));
        // RFC 5321 §4.4: one shared Received: without "for" when the queued copy has several recipients.
        assertThat(new String(body, StandardCharsets.US_ASCII)).isEqualTo(SHARED + MESSAGE);
        assertThat(queued.get()).isEqualTo(1);
    }

    @Test
    void singleRemoteRecipientKeepsForClause() throws Exception {
        String id = QueueIds.next();

        List<Path> stored = routing(maildir).deliver(delivery(id, "bob@b.test"));

        assertThat(stored).isEmpty();
        assertThat(mailRoot.resolve("a.test")).doesNotExist();
        assertThat(new String(queue.readBody(id), StandardCharsets.US_ASCII))
                .isEqualTo(trace("bob@b.test") + MESSAGE);
        assertThat(queue.list(QueueFolder.INCOMING)).singleElement()
                .satisfies(e -> assertThat(e.recipients()).hasSize(1));
        assertThat(queued.get()).isEqualTo(1);
    }

    @Test
    void localOnlyDoesNotTouchQueue() throws Exception {
        routing(maildir).deliver(delivery(QueueIds.next(), "alice@a.test"));

        assertThat(files(mailRoot.resolve("a.test/alice/new"))).hasSize(1);
        assertThat(files(queueRoot.resolve("incoming"))).isEmpty();
        assertThat(files(queueRoot.resolve("body"))).isEmpty();
        assertThat(queued.get()).isZero();
    }

    @Test
    void mixedRecipientsRollBackMaildirWhenQueueCommitFails() throws Exception {
        // The Maildir part succeeds, then incoming/ becomes a plain file so the queue commit fails.
        MailStore sabotaging = d -> {
            List<Path> paths = maildir.deliver(d);
            try {
                Path incoming = queueRoot.resolve("incoming");
                Files.delete(incoming);
                Files.writeString(incoming, "not a directory");
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            return paths;
        };

        assertThatThrownBy(() -> routing(sabotaging).deliver(
                delivery(QueueIds.next(), "alice@a.test", "bob@b.test")))
                .isInstanceOf(MailStoreException.class);

        // Review focus 1: no local copy is left behind when the message was not accepted.
        assertThat(files(mailRoot.resolve("a.test/alice/new"))).isEmpty();
        assertThat(files(queueRoot.resolve("tmp"))).isEmpty();
        assertThat(files(queueRoot.resolve("body"))).isEmpty();
        assertThat(queued.get()).isZero();
    }

    @Test
    void maildirRuntimeExceptionRollsBackQueue() throws Exception {
        MailStore broken = d -> {
            throw new IllegalStateException("bug in the local store");
        };

        assertThatThrownBy(() -> routing(broken).deliver(
                delivery(QueueIds.next(), "alice@a.test", "bob@b.test")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(files(queueRoot.resolve("tmp"))).isEmpty();
        assertThat(files(queueRoot.resolve("body"))).isEmpty();
        assertThat(files(queueRoot.resolve("incoming"))).isEmpty();
        assertThat(queued.get()).isZero();
    }

    @Test
    void maildirFailureRollsBackQueue() throws Exception {
        // A plain file where the domain folder should be makes the real MaildirStore fail.
        Files.createDirectories(mailRoot);
        Files.writeString(mailRoot.resolve("a.test"), "not a directory");

        assertThatThrownBy(() -> routing(maildir).deliver(
                delivery(QueueIds.next(), "alice@a.test", "bob@b.test")))
                .isInstanceOf(MailStoreException.class);

        assertThat(files(queueRoot.resolve("tmp"))).isEmpty();
        assertThat(files(queueRoot.resolve("body"))).isEmpty();
        assertThat(files(queueRoot.resolve("incoming"))).isEmpty();
        assertThat(queued.get()).isZero();
    }

    @Test
    void unknownLocalRecipientIsDropped() throws Exception {
        String id = QueueIds.next();

        List<Path> stored = routing(maildir).deliver(delivery(id, "ghost@a.test", "alice@a.test"));

        assertThat(stored).hasSize(1);
        assertThat(files(mailRoot.resolve("a.test/alice/new"))).hasSize(1);
        assertThat(mailRoot.resolve("a.test/ghost")).doesNotExist();
        assertThat(warnings).contains("WARNING smtpd: " + id + ": dropping mail for unknown local user <ghost@a.test>");
    }

    @Test
    void allRecipientsDroppedIsNotAnError() throws Exception {
        String id = QueueIds.next();

        List<Path> stored = routing(maildir).deliver(delivery(id, "ghost@a.test"));

        assertThat(stored).isEmpty();
        assertThat(mailRoot.resolve("a.test/ghost")).doesNotExist();
        assertThat(files(queueRoot.resolve("incoming"))).isEmpty();
        assertThat(queued.get()).isZero();
    }
}
