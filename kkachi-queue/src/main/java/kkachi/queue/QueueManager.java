package kkachi.queue;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.common.QueueIds;
import kkachi.queue.RecipientState.Status;
import kkachi.queue.bounce.DsnBuilder;
import kkachi.queue.transport.DeliveryRequest;
import kkachi.queue.transport.Outcome;
import kkachi.queue.transport.RecipientResult;
import kkachi.queue.transport.Transport;
import kkachi.store.BodyType;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import kkachi.store.RecipientCopy;

/**
 * Picks queued messages and delivers them (spec sections 8.4 to 8.6, 9.3, 9.5).
 *
 * <p>One virtual scheduler thread scans {@code incoming/} and due {@code deferred/} envelopes, moves
 * each to {@code active/} and hands it to a virtual worker thread; at most {@code processLimit}
 * workers run at once. The scheduler wakes on {@link #wakeUp()}, when a worker finishes, at the
 * earliest deferred retry time, and at least every {@code runDelay}.
 */
public final class QueueManager implements AutoCloseable {

    private static final Logger QMGR = Logger.getLogger("qmgr");
    private static final Logger SMTP = Logger.getLogger("smtp");
    private static final Logger BOUNCE = Logger.getLogger("bounce");
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);
    private static final byte[] NO_BYTES = new byte[0];

    private final QueueConfig config;
    private final QueueStore store;
    private final Transport transport;
    private final MailStore bounceStore;
    private final Clock clock;
    private final DsnBuilder dsn;

    private final Semaphore permits;
    /** Queue ids handed to a worker and not yet finished; never picked twice. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Map<String, Thread> workers = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition signal = lock.newCondition();
    private boolean signalled;
    private volatile boolean closed;
    private Thread scheduler;

    public QueueManager(QueueConfig config, QueueStore store, Transport transport, MailStore bounceStore,
            Clock clock) {
        this.config = config;
        this.store = store;
        this.transport = transport;
        this.bounceStore = bounceStore;
        this.clock = clock;
        this.dsn = new DsnBuilder(config.myhostname(), clock);
        this.permits = new Semaphore(config.processLimit());
    }

    /** Starts the scheduler thread. The caller has already run {@link QueueStore#recover()}. */
    public synchronized void start() {
        if (scheduler != null || closed) {
            throw new IllegalStateException("already started or closed");
        }
        scheduler = Thread.ofVirtual().name("qmgr").start(this::schedule);
    }

    /** Asks the scheduler to scan the queue now, for example right after a message was queued. */
    public void wakeUp() {
        lock.lock();
        try {
            signalled = true;
            signal.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Spec 8.6: start no new deliveries, interrupt running ones and wait up to five seconds. Envelopes of
     * interrupted deliveries stay in {@code active/}; the next {@code recover()} returns them to the queue.
     */
    @Override
    public void close() {
        Thread s;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            s = scheduler;
        }
        long deadline = System.nanoTime() + CLOSE_WAIT.toNanos();
        try {
            if (s != null) {
                s.interrupt();
                s.join(remaining(deadline));
            }
            // The scheduler has stopped, so no new worker can appear after this snapshot.
            List<Thread> running = new ArrayList<>(workers.values());
            running.forEach(Thread::interrupt);
            for (Thread w : running) {
                w.join(remaining(deadline));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Duration remaining(long deadlineNanos) {
        return Duration.ofNanos(Math.max(1, deadlineNanos - System.nanoTime()));
    }

    // ---- scheduler ----

    private void schedule() {
        while (!closed) {
            Duration wait = config.runDelay();
            try {
                Instant earliest = pickAndDispatch();
                if (earliest != null) {
                    Duration untilDue = Duration.between(clock.instant(), earliest);
                    if (untilDue.compareTo(wait) < 0) {
                        wait = untilDue.isNegative() || untilDue.isZero() ? Duration.ofMillis(1) : untilDue;
                    }
                }
            } catch (IOException | RuntimeException e) {
                QMGR.log(Level.WARNING, ": queue scan failed: " + e.getMessage(), e);
            }
            try {
                awaitSignal(wait);
            } catch (InterruptedException e) {
                return; // close()
            }
        }
    }

    private void awaitSignal(Duration wait) throws InterruptedException {
        lock.lock();
        try {
            long nanos = wait.toNanos();
            while (!signalled && nanos > 0 && !closed) {
                nanos = signal.awaitNanos(nanos);
            }
            signalled = false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Spec 8.4: all of {@code incoming/} plus due {@code deferred/} envelopes, oldest arrival first.
     *
     * @return the earliest retry time of a deferred envelope that is not due yet, or null
     */
    private Instant pickAndDispatch() throws IOException {
        Instant now = clock.instant();
        List<Candidate> due = new ArrayList<>();
        for (Envelope e : store.list(QueueFolder.INCOMING)) {
            due.add(new Candidate(e, QueueFolder.INCOMING));
        }
        Instant earliest = null;
        for (Envelope e : store.list(QueueFolder.DEFERRED)) {
            if (!e.nextAttempt().isAfter(now)) {
                due.add(new Candidate(e, QueueFolder.DEFERRED));
            } else if (earliest == null || e.nextAttempt().isBefore(earliest)) {
                earliest = e.nextAttempt();
            }
        }
        due.sort((a, b) -> a.envelope().arrival().compareTo(b.envelope().arrival()));
        for (Candidate c : due) {
            String id = c.envelope().queueId();
            if (closed) {
                break;
            }
            if (inFlight.contains(id)) {
                continue; // a worker is still finishing it
            }
            if (!permits.tryAcquire()) {
                break; // a finishing worker signals us, so there is no need to spin
            }
            inFlight.add(id);
            try {
                store.move(id, c.folder(), QueueFolder.ACTIVE);
            } catch (IOException e) {
                QMGR.fine(": " + id + ": could not move to active: " + e.getMessage());
                inFlight.remove(id);
                permits.release();
                continue;
            }
            Thread worker = Thread.ofVirtual().name("qmgr-" + id).unstarted(() -> runWorker(c.envelope()));
            workers.put(id, worker);
            worker.start();
        }
        return earliest;
    }

    private record Candidate(Envelope envelope, QueueFolder folder) {}

    private void runWorker(Envelope env) {
        String id = env.queueId();
        try {
            deliver(env);
        } catch (InterruptedException e) {
            QMGR.info(": " + id + ": delivery interrupted, left in active queue");
        } catch (IOException | RuntimeException e) {
            if (closed) {
                // close() interrupted file I/O (ClosedByInterruptException); the envelope stays in active/.
                QMGR.info(": " + id + ": delivery interrupted, left in active queue");
                return;
            }
            QMGR.log(Level.SEVERE, ": " + id + ": delivery failed, left in active queue until restart: " + e.getMessage(), e);
        } finally {
            workers.remove(id);
            inFlight.remove(id);
            permits.release();
            wakeUp(); // spec 8.4: the scheduler also wakes when a delivery finishes
        }
    }

    // ---- one delivery run ----

    private void deliver(Envelope env) throws IOException, InterruptedException {
        String id = env.queueId();
        List<RecipientState> todo = env.unfinished();
        QMGR.info(": " + id + ": from=<" + env.sender() + ">, size=" + env.size() + ", nrcpt=" + todo.size()
                + " (queue active)");
        byte[] message = store.readBody(id);

        List<RecipientResult> results = new ArrayList<>();
        if (countReceived(message) >= config.hopcountLimit()) {
            // RFC 5321 §6.3: a message with too many Received: headers is in a loop; 5.4.6 per RFC 3463.
            for (RecipientState r : todo) {
                results.add(new RecipientResult(r.address(), Outcome.BOUNCED, "none", "too many hops", "5.4.6", ""));
            }
        } else {
            for (Map.Entry<String, List<MailAddress>> group : byDomain(todo).entrySet()) {
                DeliveryRequest req = new DeliveryRequest(id, env.sender(), group.getKey(), group.getValue(),
                        env.body(), message);
                results.addAll(transport.deliver(req)); // InterruptedException: leave active untouched
            }
        }
        checkOpen();
        finish(env, message, results);
    }

    /** Applies the results of one run (spec 8.5). */
    private void finish(Envelope env, byte[] message, List<RecipientResult> results)
            throws IOException, InterruptedException {
        String id = env.queueId();
        Instant now = clock.instant();
        Map<String, RecipientResult> byRcpt = new LinkedHashMap<>();
        for (RecipientResult r : results) {
            byRcpt.put(r.recipient().key(), r);
        }
        String delay = String.format(Locale.ROOT, "%.1f", Duration.between(env.arrival(), now).toMillis() / 1000.0);

        List<RecipientState> updated = new ArrayList<>();
        List<RecipientResult> toBounce = new ArrayList<>();
        for (RecipientState r : env.recipients()) {
            RecipientResult res = (r.status() == Status.PENDING || r.status() == Status.DEFERRED)
                    ? byRcpt.get(r.address().key()) : null;
            if (res == null) {
                updated.add(r);
                continue;
            }
            Status status = switch (res.outcome()) {
                case SENT -> Status.SENT;
                case DEFERRED -> Status.DEFERRED;
                case BOUNCED -> Status.BOUNCED;
            };
            int tries = r.attempts() + 1;
            SMTP.info(": " + id + ": to=<" + r.address() + ">, relay=" + res.relay() + ", delay=" + delay + ", tries="
                    + tries + ", status=" + status.name().toLowerCase(Locale.ROOT) + " (" + why(res) + ")");
            if (status == Status.BOUNCED) {
                toBounce.add(res);
                status = Status.DEFERRED; // written as bounced only after the bounce is stored (spec 8.5)
            }
            updated.add(new RecipientState(r.address(), status, tries, res.relay(), res.reply()));
        }

        boolean expired = !now.isBefore(env.arrival().plus(config.maximalLifetime()));
        List<String> bounceKeys = new ArrayList<>();
        for (RecipientResult b : toBounce) {
            bounceKeys.add(b.recipient().key());
        }
        if (expired) {
            // Spec 8.5: still deferred after maximal_queue_lifetime, so give up (RFC 3463 4.4.7).
            for (RecipientState r : updated) {
                if (r.status() == Status.DEFERRED && !bounceKeys.contains(r.address().key())) {
                    toBounce.add(new RecipientResult(r.address(), Outcome.BOUNCED, r.relay(), r.lastReply(),
                            "4.4.7", hostOf(r.relay())));
                    bounceKeys.add(r.address().key());
                }
            }
        }

        if (!toBounce.isEmpty()) {
            if (!sendBounce(env, message, toBounce)) {
                if (expired) {
                    QMGR.severe(": " + id + ": bounce could not be stored, message dropped");
                    remove(id);
                    return;
                }
                // Keep them deferred: the next run delivers to the remote server again and, if it still
                // refuses, builds the bounce again. One extra delivery attempt is harmless (the remote
                // just refuses once more) and keeps the envelope free of a separate "bounce owed" state.
                bounceKeys.clear();
            }
            List<RecipientState> marked = new ArrayList<>();
            for (RecipientState r : updated) {
                marked.add(bounceKeys.contains(r.address().key())
                        ? new RecipientState(r.address(), Status.BOUNCED, r.attempts(), r.relay(), r.lastReply())
                        : r);
            }
            updated = marked;
        }

        checkOpen(); // never take a destructive step once close() has begun
        Envelope next = env.with(updated, env.attempts(), env.nextAttempt());
        if (next.unfinished().isEmpty()) {
            remove(id);
            return;
        }
        int attempts = env.attempts() + 1;
        Instant nextAttempt = now.plus(Backoff.delay(attempts, config.minimalBackoff(), config.maximalBackoff()));
        store.update(env.with(updated, attempts, nextAttempt), QueueFolder.ACTIVE);
        store.move(id, QueueFolder.ACTIVE, QueueFolder.DEFERRED);
    }

    /**
     * Spec 8.6: once close() has begun (or this worker was interrupted), stop so the envelope stays in
     * {@code active/} untouched. A failure caused by the interrupt must never lead to a destructive branch.
     */
    private void checkOpen() throws InterruptedException {
        if (closed || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("closing");
        }
    }

    private void remove(String id) throws IOException {
        store.delete(id, QueueFolder.ACTIVE);
        QMGR.info(": " + id + ": removed");
    }

    /**
     * Spec 9.3: one DSN for all recipients that failed in this run, with a null reverse-path.
     *
     * @return false if the bounce could not be stored and must be tried again; true if it was stored
     *     or must never be sent
     */
    private boolean sendBounce(Envelope env, byte[] message, List<RecipientResult> failed)
            throws InterruptedException {
        String id = env.queueId();
        if (env.sender().isEmpty()) {
            // RFC 5321 §4.5.5: never send a bounce for a message with a null reverse-path.
            QMGR.warning(": " + id + ": from=<>, bounce not sent for null sender");
            return true;
        }
        MailAddress sender;
        try {
            sender = MailAddress.parse(env.sender());
        } catch (AddressSyntaxException e) {
            QMGR.warning(": " + id + ": bounce not sent, bad sender address: " + e.getMessage());
            return true;
        }
        byte[] report = dsn.build(env, message, failed);
        // RFC 6152 §3: the DSN copies the original headers raw, so it may carry 8-bit bytes; mark it so a
        // later relay announces BODY=8BITMIME (or refuses) instead of sending 8-bit data as 7-bit.
        BodyType bodyType = hasHighBit(report) ? BodyType.EIGHT_BIT_MIME : BodyType.SEVEN_BIT;
        String bounceId = QueueIds.next();
        try {
            // RFC 5321 §4.5.5: the bounce itself has an empty reverse-path.
            bounceStore.deliver(new Delivery("", List.of(new RecipientCopy(sender, NO_BYTES)), report, "bounce",
                    bounceId, NO_BYTES, bodyType));
        } catch (MailStoreException e) {
            checkOpen(); // an interrupted write (ClosedByInterruptException) is not a storage failure
            QMGR.warning(": " + id + ": bounce could not be stored: " + e.getMessage());
            return false;
        }
        BOUNCE.info(": " + id + ": sender non-delivery notification: " + bounceId);
        return true;
    }

    private static boolean hasHighBit(byte[] bytes) {
        for (byte b : bytes) {
            if (b < 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Spec 10: a refusal from a remote server is quoted as {@code host mx.c.test said: 451 ...};
     * a success reply and Kkachi's own reasons (DNS, connection refused) are shown as they are.
     */
    private static String why(RecipientResult res) {
        if (res.outcome() != Outcome.SENT && !res.remoteMta().isEmpty()) {
            return "host " + res.remoteMta() + " said: " + res.reply();
        }
        return res.reply();
    }

    /** Unfinished recipients grouped by lower-case domain, keeping first-seen order (spec 8.4). */
    private static Map<String, List<MailAddress>> byDomain(List<RecipientState> todo) {
        Map<String, List<MailAddress>> groups = new LinkedHashMap<>();
        for (RecipientState r : todo) {
            groups.computeIfAbsent(r.address().domain().toLowerCase(Locale.ROOT), d -> new ArrayList<>())
                    .add(r.address());
        }
        return groups;
    }

    /** {@code mx.b.test[127.0.0.1]:25} to {@code mx.b.test}; empty when no server answered. */
    private static String hostOf(String relay) {
        if (relay.isEmpty() || relay.equals("none") || relay.equals("-")) {
            return "";
        }
        int bracket = relay.indexOf('[');
        return bracket >= 0 ? relay.substring(0, bracket) : relay;
    }

    /** Spec 9.5: {@code Received:} fields at the start of a header line, ignoring case. */
    static int countReceived(byte[] message) {
        int count = 0;
        int i = 0;
        while (i < message.length) {
            int end = i;
            while (end < message.length && message[end] != '\n') {
                end++;
            }
            int contentEnd = end > i && message[end - 1] == '\r' ? end - 1 : end;
            if (contentEnd == i) {
                break; // RFC 5322 §2.1: the empty line ends the header section
            }
            if (startsWithIgnoreCase(message, i, contentEnd, "received:")) {
                count++;
            }
            i = end + 1;
        }
        return count;
    }

    private static boolean startsWithIgnoreCase(byte[] b, int from, int to, String prefix) {
        if (to - from < prefix.length()) {
            return false;
        }
        for (int k = 0; k < prefix.length(); k++) {
            if (Character.toLowerCase((char) (b[from + k] & 0xFF)) != prefix.charAt(k)) {
                return false;
            }
        }
        return true;
    }
}
