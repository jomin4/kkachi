package kkachi.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.queue.RecipientState.Status;
import kkachi.queue.RecordingTransport.Recorded;
import kkachi.store.BodyType;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QueueManagerTest {

    private static final Duration MIN_BACKOFF = Duration.ofMillis(50);
    private static final QueueConfig CONFIG = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
            Duration.ofHours(1), Duration.ofMillis(100), 10, 50);
    private static final String MESSAGE = "From: alice@a.test\r\nSubject: hi\r\n\r\nbody\r\n";

    @TempDir Path root;
    QueueStore store;
    RecordingTransport transport;
    RecordingMailStore bounces;
    QueueManager manager;

    /** Records bounce deliveries; can be told to fail. */
    static final class RecordingMailStore implements MailStore {
        final List<Delivery> deliveries = new CopyOnWriteArrayList<>();
        final AtomicBoolean failing = new AtomicBoolean();
        /** When set, deliver blocks until interrupted, then fails like an interrupted FileChannel write. */
        final AtomicBoolean blocking = new AtomicBoolean();
        volatile int calls;

        @Override
        public List<Path> deliver(Delivery delivery) throws MailStoreException {
            calls++;
            if (blocking.get()) {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    // ClosedByInterruptException leaves the interrupt status set; MaildirStore wraps it.
                    Thread.currentThread().interrupt();
                    throw new MailStoreException("interrupted", new java.nio.channels.ClosedByInterruptException());
                }
            }
            if (failing.get()) {
                throw new MailStoreException("disk full", new IOException("disk full"));
            }
            deliveries.add(delivery);
            return List.of();
        }

        String text(int index) {
            return new String(deliveries.get(index).message(), StandardCharsets.ISO_8859_1);
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        store = new QueueStore(root);
        store.recover();
        transport = new RecordingTransport();
        bounces = new RecordingMailStore();
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    private void start(QueueConfig config) {
        manager = new QueueManager(config, store, transport, bounces, Clock.systemUTC());
        manager.start();
    }

    private static MailAddress addr(String s) {
        try {
            return MailAddress.parse(s);
        } catch (AddressSyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private String enqueue(String sender, String message, String... rcpts) throws IOException {
        String id = kkachi.common.QueueIds.next();
        Instant now = Instant.now();
        List<RecipientState> list = new ArrayList<>();
        for (String r : rcpts) {
            list.add(RecipientState.pending(addr(r)));
        }
        Envelope env = new Envelope(id, sender, now, message.length(), BodyType.SEVEN_BIT, 0, now, list);
        store.prepare(env, message.getBytes(StandardCharsets.UTF_8)).commit();
        return id;
    }

    private String enqueueTo(String... rcpts) throws IOException {
        return enqueue("alice@a.test", MESSAGE, rcpts);
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting for: " + what);
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }
    }

    private long count(String dir) {
        try (Stream<Path> s = Files.list(root.resolve(dir))) {
            return s.count();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean queueEmpty() {
        return count("body") == 0 && count("incoming") == 0 && count("active") == 0 && count("deferred") == 0;
    }

    private List<Envelope> list(QueueFolder folder) {
        try {
            return store.list(folder);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Status statusOf(Envelope env, String rcpt) {
        return env.recipients().stream().filter(r -> r.address().toString().equals(rcpt)).findFirst()
                .orElseThrow().status();
    }

    @Test
    void sentMessageIsRemoved() throws Exception {
        transport.script("b.test", RecordingTransport.sent());
        enqueueTo("bob@b.test");
        start(CONFIG);
        await("one request", () -> transport.requests().size() == 1);
        await("queue empty", this::queueEmpty);
        assertThat(bounces.calls).isZero();
    }

    @Test
    void groupsByDomain() throws Exception {
        transport.script("b.test", RecordingTransport.sent()).script("c.test", RecordingTransport.sent());
        enqueueTo("bob@b.test", "Carol@B.TEST", "dan@c.test");
        start(CONFIG);
        await("queue empty", this::queueEmpty);
        List<Recorded> reqs = transport.requests();
        assertThat(reqs).hasSize(2);
        assertThat(reqs.get(0).request().domain()).isEqualTo("b.test");
        assertThat(reqs.get(0).request().recipients()).containsExactly(addr("bob@b.test"), addr("Carol@B.TEST"));
        assertThat(reqs.get(1).request().domain()).isEqualTo("c.test");
        assertThat(reqs.get(1).request().recipients()).containsExactly(addr("dan@c.test"));
    }

    @Test
    void deferredIsRetriedWithBackoff() throws Exception {
        List<Envelope> seenOnRetry = new CopyOnWriteArrayList<>();
        transport.script("b.test", RecordingTransport.deferred());
        transport.hook(req -> {
            if (transport.requests().size() == 2) {
                // The envelope is in active/ exactly as it was written to deferred/ after the first try.
                seenOnRetry.addAll(list(QueueFolder.ACTIVE));
                transport.script("b.test", RecordingTransport.sent());
            }
        });
        enqueueTo("bob@b.test");
        start(CONFIG);
        await("queue empty", () -> transport.requests().size() == 2 && queueEmpty());

        List<Recorded> reqs = transport.requests();
        assertThat(reqs).hasSize(2);
        assertThat(seenOnRetry).hasSize(1);
        Envelope afterFirst = seenOnRetry.get(0);
        assertThat(afterFirst.attempts()).isEqualTo(1);
        assertThat(statusOf(afterFirst, "bob@b.test")).isEqualTo(Status.DEFERRED);
        assertThat(afterFirst.recipients().get(0).attempts()).isEqualTo(1);
        assertThat(afterFirst.recipients().get(0).lastReply()).isEqualTo("451 4.3.0 try later");
        assertThat(afterFirst.recipients().get(0).relay()).isEqualTo("mx.b.test[127.0.0.1]:25");
        Instant next = afterFirst.nextAttempt();
        assertThat(next).isAfterOrEqualTo(reqs.get(0).at().plus(MIN_BACKOFF));
        assertThat(next).isBeforeOrEqualTo(reqs.get(1).at());
        assertThat(next).isBefore(reqs.get(0).at().plus(MIN_BACKOFF).plusSeconds(2));
    }

    @Test
    void deferredRetryDoesNotWaitForRunDelay() throws Exception {
        QueueConfig slowRuns = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ofHours(1), Duration.ofHours(1), 10, 50);
        transport.script("b.test", RecordingTransport.deferred());
        transport.hook(req -> {
            if (transport.requests().size() == 2) {
                transport.script("b.test", RecordingTransport.sent());
            }
        });
        enqueueTo("bob@b.test");
        start(slowRuns);
        await("retried and removed", () -> transport.requests().size() == 2 && queueEmpty());
    }

    @Test
    void wakeUpPicksNewMail() throws Exception {
        QueueConfig slowRuns = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ofHours(1), Duration.ofHours(1), 10, 50);
        transport.script("b.test", RecordingTransport.sent());
        start(slowRuns);
        enqueueTo("bob@b.test");
        manager.wakeUp();
        await("delivered and removed", () -> transport.requests().size() == 1 && queueEmpty());
    }

    @Test
    void bounceIsImmediateEvenWhileOthersDefer() throws Exception {
        List<Envelope> seenOnRetry = new CopyOnWriteArrayList<>();
        List<Integer> bouncesOnRetry = new CopyOnWriteArrayList<>();
        transport.script("b.test", rcpt -> rcpt.localPart().equals("bob")
                ? RecordingTransport.bounced().apply(rcpt)
                : RecordingTransport.deferred().apply(rcpt));
        transport.hook(req -> {
            if (transport.requests().size() == 2) {
                seenOnRetry.addAll(list(QueueFolder.ACTIVE));
                bouncesOnRetry.add(bounces.deliveries.size());
            }
        });
        enqueueTo("bob@b.test", "carol@b.test");
        start(CONFIG);
        await("second attempt", () -> transport.requests().size() >= 2 && !seenOnRetry.isEmpty());

        assertThat(bouncesOnRetry).containsExactly(1);
        Envelope afterFirst = seenOnRetry.get(0);
        assertThat(statusOf(afterFirst, "bob@b.test")).isEqualTo(Status.BOUNCED);
        assertThat(statusOf(afterFirst, "carol@b.test")).isEqualTo(Status.DEFERRED);
        assertThat(transport.requests().get(1).request().recipients()).containsExactly(addr("carol@b.test"));

        Delivery dsn = bounces.deliveries.get(0);
        assertThat(dsn.reversePath()).isEmpty();
        assertThat(dsn.copies()).hasSize(1);
        assertThat(dsn.copies().get(0).recipient()).isEqualTo(addr("alice@a.test"));
        assertThat(dsn.bodyType()).isEqualTo(BodyType.SEVEN_BIT);
        assertThat(bounces.text(0)).contains("To: <alice@a.test>\r\n")
                .contains("Final-Recipient: rfc822; bob@b.test\r\n")
                .doesNotContain("Final-Recipient: rfc822; carol@b.test");
    }

    @Test
    void lifetimeExpiryBounces() throws Exception {
        QueueConfig shortLife = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ofMillis(300), Duration.ofMillis(100), 10, 50);
        transport.script("b.test", RecordingTransport.deferred());
        enqueueTo("bob@b.test");
        start(shortLife);
        await("queue empty", this::queueEmpty);
        assertThat(transport.requests().size()).isGreaterThanOrEqualTo(2);
        assertThat(bounces.deliveries).hasSize(1);
        assertThat(bounces.text(0)).contains("Final-Recipient: rfc822; bob@b.test\r\n")
                .contains("Status: 4.4.7\r\n")
                .contains("Remote-MTA: dns; mx.b.test\r\n")
                .contains("Diagnostic-Code: smtp; 451 4.3.0 try later\r\n");
    }

    @Test
    void zeroLifetimeBouncesAfterFirstAttempt() throws Exception {
        QueueConfig noLife = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ZERO, Duration.ofMillis(100), 10, 50);
        transport.script("b.test", RecordingTransport.deferred());
        enqueueTo("bob@b.test");
        start(noLife);
        await("queue empty", this::queueEmpty);
        assertThat(transport.requests()).hasSize(1);
        assertThat(bounces.text(0)).contains("Status: 4.4.7\r\n");
    }

    @Test
    void bounceWithEightBitHeadersIsStoredAsEightBit() throws Exception {
        // DsnBuilder copies the original headers raw, so a raw UTF-8 Subject makes the bounce 8-bit;
        // it must say so, or a relay would send it without BODY=8BITMIME (RFC 6152 §3).
        transport.script("b.test", RecordingTransport.bounced());
        enqueue("alice@a.test", "From: alice@a.test\r\nSubject: caf\u00e9\r\n\r\nbody\r\n", "bob@b.test");
        start(CONFIG);
        await("queue empty", () -> bounces.deliveries.size() == 1 && queueEmpty());
        assertThat(bounces.deliveries.get(0).bodyType()).isEqualTo(BodyType.EIGHT_BIT_MIME);
    }

    @Test
    void logLinesNameTheHostThatAnswered() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord r) {
                lines.add(r.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        java.util.logging.Logger smtp = java.util.logging.Logger.getLogger("smtp");
        smtp.addHandler(capture);
        try {
            transport.script("b.test", RecordingTransport.bounced());
            transport.script("c.test", RecordingTransport.deferred());
            transport.script("d.test", rcpt -> new kkachi.queue.transport.RecipientResult(rcpt,
                    kkachi.queue.transport.Outcome.DEFERRED, "none",
                    "connect to mx.d.test[127.0.0.1]:25: Connection refused", "4.4.1", ""));
            transport.script("e.test", RecordingTransport.sent());
            enqueueTo("bob@b.test", "carol@c.test", "dan@d.test", "erin@e.test");
            start(CONFIG);
            await("four log lines", () -> lines.size() >= 4);
        } finally {
            smtp.removeHandler(capture);
        }
        // Spec 10: replies from a remote server are quoted as "host X said: ...", Kkachi's own reasons plainly.
        assertThat(lines).anyMatch(l -> l.endsWith(
                "status=bounced (host mx.b.test said: 550 5.1.1 <bob@b.test>: User unknown)"));
        assertThat(lines).anyMatch(l -> l.endsWith("status=deferred (host mx.c.test said: 451 4.3.0 try later)"));
        assertThat(lines).anyMatch(l -> l.contains("to=<dan@d.test>, relay=none, ") && l.endsWith(
                "status=deferred (connect to mx.d.test[127.0.0.1]:25: Connection refused)"));
        assertThat(lines).anyMatch(l -> l.endsWith("status=sent (250 2.0.0 Ok)"));
    }

    @Test
    void nullSenderIsNeverBounced() throws Exception {
        transport.script("b.test", RecordingTransport.bounced());
        enqueue("", MESSAGE, "bob@b.test");
        start(CONFIG);
        await("queue empty", () -> transport.requests().size() == 1 && queueEmpty());
        assertThat(bounces.calls).isZero();
    }

    @Test
    void hopLimitBounces() throws Exception {
        StringBuilder msg = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            msg.append("Received: from x").append(i).append(" by y\r\n");
            msg.append("received: from z").append(i).append("\r\n\tby w\r\n");
        }
        msg.append("Subject: loop\r\n\r\nReceived: not a header\r\n");
        enqueue("alice@a.test", msg.toString(), "bob@b.test");
        start(CONFIG);
        await("queue empty", this::queueEmpty);
        assertThat(transport.requests()).isEmpty();
        assertThat(bounces.deliveries).hasSize(1);
        assertThat(bounces.text(0)).contains("Final-Recipient: rfc822; bob@b.test\r\n")
                .contains("Status: 5.4.6\r\n")
                .contains("too many hops");
    }

    @Test
    void belowHopLimitIsDelivered() throws Exception {
        StringBuilder msg = new StringBuilder();
        for (int i = 0; i < 49; i++) {
            msg.append("Received: from x").append(i).append("\r\n");
        }
        msg.append("Subject: ok\r\n\r\n");
        for (int i = 0; i < 10; i++) {
            msg.append("Received: in body\r\n");
        }
        transport.script("b.test", RecordingTransport.sent());
        enqueue("alice@a.test", msg.toString(), "bob@b.test");
        start(CONFIG);
        await("queue empty", () -> transport.requests().size() == 1 && queueEmpty());
        assertThat(bounces.calls).isZero();
    }

    @Test
    void bounceStoreFailureKeepsMessage() throws Exception {
        List<Envelope> seenOnRetry = new CopyOnWriteArrayList<>();
        bounces.failing.set(true);
        transport.script("b.test", RecordingTransport.bounced());
        transport.hook(req -> {
            if (transport.requests().size() == 2) {
                seenOnRetry.addAll(list(QueueFolder.ACTIVE));
                bounces.failing.set(false);
            }
        });
        enqueueTo("bob@b.test");
        start(CONFIG);
        await("queue empty", () -> transport.requests().size() == 2 && queueEmpty());

        assertThat(seenOnRetry).hasSize(1);
        assertThat(statusOf(seenOnRetry.get(0), "bob@b.test")).isEqualTo(Status.DEFERRED);
        assertThat(seenOnRetry.get(0).attempts()).isEqualTo(1);
        assertThat(bounces.calls).isEqualTo(2);
        assertThat(bounces.deliveries).hasSize(1);
        assertThat(bounces.text(0)).contains("Final-Recipient: rfc822; bob@b.test\r\n");
    }

    @Test
    void bounceStoreFailureAfterLifetimeDropsMessage() throws Exception {
        QueueConfig noLife = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ZERO, Duration.ofMillis(100), 10, 50);
        bounces.failing.set(true);
        transport.script("b.test", RecordingTransport.bounced());
        enqueueTo("bob@b.test");
        start(noLife);
        await("queue empty", () -> transport.requests().size() == 1 && queueEmpty());
        assertThat(bounces.calls).isEqualTo(1);
    }

    @Test
    void processLimitIsRespected() throws Exception {
        QueueConfig two = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ofHours(1), Duration.ofMillis(100), 2, 50);
        transport.script("b.test", RecordingTransport.sent());
        transport.hook(req -> Thread.sleep(200));
        for (int i = 0; i < 5; i++) {
            enqueueTo("bob@b.test");
        }
        start(two);
        await("all delivered", () -> transport.requests().size() == 5 && queueEmpty());
        assertThat(transport.maxInProgress()).isEqualTo(2);
    }

    @Test
    void closeLeavesActive() throws Exception {
        transport.script("b.test", RecordingTransport.sent());
        transport.hook(req -> Thread.sleep(60_000));
        String id = enqueueTo("bob@b.test");
        start(CONFIG);
        await("transport blocked", () -> transport.inProgress() == 1);

        long t0 = System.nanoTime();
        manager.close();
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(5));

        await("worker left the transport", () -> transport.inProgress() == 0);
        assertThat(list(QueueFolder.ACTIVE)).extracting(Envelope::queueId).containsExactly(id);
        assertThat(statusOf(list(QueueFolder.ACTIVE).get(0), "bob@b.test")).isEqualTo(Status.PENDING);
        assertThat(count("incoming") + count("deferred")).isZero();
        assertThat(count("body")).isEqualTo(1);
    }

    @Test
    void closeDuringExpiredBounceLeavesActive() throws Exception {
        QueueConfig noLife = new QueueConfig("mail.a.test", MIN_BACKOFF, Duration.ofMillis(200),
                Duration.ZERO, Duration.ofMillis(100), 10, 50);
        bounces.blocking.set(true);
        transport.script("b.test", RecordingTransport.bounced());
        String id = enqueueTo("bob@b.test");
        start(noLife);
        await("bounce store entered", () -> bounces.calls == 1);

        manager.close();

        assertThat(list(QueueFolder.ACTIVE)).extracting(Envelope::queueId).containsExactly(id);
        assertThat(statusOf(list(QueueFolder.ACTIVE).get(0), "bob@b.test")).isEqualTo(Status.PENDING);
        assertThat(count("incoming") + count("deferred")).isZero();
        assertThat(count("body")).isEqualTo(1);
        assertThat(bounces.deliveries).isEmpty();
    }

    @Test
    void configRejectsNonPositiveValues() {
        assertThatThrownBy(() -> new QueueConfig("h", Duration.ZERO, Duration.ofSeconds(1), Duration.ZERO,
                Duration.ofSeconds(1), 1, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QueueConfig("h", Duration.ofMillis(1), Duration.ofSeconds(1), Duration.ZERO,
                Duration.ZERO, 1, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QueueConfig("h", Duration.ofMillis(1), Duration.ofSeconds(1), Duration.ZERO,
                Duration.ofSeconds(1), 0, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new QueueConfig("h", Duration.ofMillis(1), Duration.ofMillis(1), Duration.ZERO,
                Duration.ofMillis(1), 1, 50).processLimit()).isEqualTo(1);
    }
}
