package kkachi.queue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import kkachi.common.MailAddress;
import kkachi.queue.transport.DeliveryRequest;
import kkachi.queue.transport.Outcome;
import kkachi.queue.transport.RecipientResult;
import kkachi.queue.transport.Transport;

/**
 * Test transport: answers each recipient from a per-domain script and records every request.
 * Unscripted domains get a DEFERRED result with reply {@code "no script"}.
 */
public final class RecordingTransport implements Transport {

    /** One received request and the moment {@link #deliver} was entered. */
    public record Recorded(Instant at, DeliveryRequest request) {}

    /** Runs at the start of every request; may block (interruptibly) to simulate a slow peer. */
    @FunctionalInterface
    public interface Hook {
        void onRequest(DeliveryRequest request) throws InterruptedException;
    }

    private final Map<String, Function<MailAddress, RecipientResult>> scripts = new ConcurrentHashMap<>();
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger inProgress = new AtomicInteger();
    private final AtomicInteger maxInProgress = new AtomicInteger();
    private volatile Hook hook = r -> { };

    /** Sets (or replaces) the responder for a domain. */
    public RecordingTransport script(String domain, Function<MailAddress, RecipientResult> responder) {
        scripts.put(domain.toLowerCase(Locale.ROOT), responder);
        return this;
    }

    public RecordingTransport hook(Hook newHook) {
        this.hook = newHook;
        return this;
    }

    /** Snapshot of all requests received so far, in arrival order. */
    public List<Recorded> requests() {
        return List.copyOf(requests);
    }

    public int inProgress() {
        return inProgress.get();
    }

    /** Highest number of requests that were in {@link #deliver} at the same time. */
    public int maxInProgress() {
        return maxInProgress.get();
    }

    @Override
    public List<RecipientResult> deliver(DeliveryRequest request) throws InterruptedException {
        requests.add(new Recorded(Instant.now(), request));
        int now = inProgress.incrementAndGet();
        maxInProgress.accumulateAndGet(now, Math::max);
        try {
            hook.onRequest(request);
            Function<MailAddress, RecipientResult> responder =
                    scripts.getOrDefault(request.domain().toLowerCase(Locale.ROOT),
                            rcpt -> result(rcpt, Outcome.DEFERRED, "no script", "4.0.0"));
            List<RecipientResult> results = new ArrayList<>();
            for (MailAddress rcpt : request.recipients()) {
                results.add(responder.apply(rcpt));
            }
            return results;
        } finally {
            inProgress.decrementAndGet();
        }
    }

    /** A result as if {@code mx.<domain>} on 127.0.0.1 had answered. */
    public static RecipientResult result(MailAddress rcpt, Outcome outcome, String reply, String status) {
        String mx = "mx." + rcpt.domain().toLowerCase(Locale.ROOT);
        return new RecipientResult(rcpt, outcome, mx + "[127.0.0.1]:25", reply, status, mx);
    }

    public static Function<MailAddress, RecipientResult> sent() {
        return rcpt -> result(rcpt, Outcome.SENT, "250 2.0.0 Ok", "2.0.0");
    }

    public static Function<MailAddress, RecipientResult> deferred() {
        return rcpt -> result(rcpt, Outcome.DEFERRED, "451 4.3.0 try later", "4.3.0");
    }

    public static Function<MailAddress, RecipientResult> bounced() {
        return rcpt -> result(rcpt, Outcome.BOUNCED, "550 5.1.1 <" + rcpt + ">: User unknown", "5.1.1");
    }
}
