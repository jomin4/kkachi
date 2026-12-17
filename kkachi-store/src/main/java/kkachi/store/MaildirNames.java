package kkachi.store;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Generates unique Maildir file names of the form
 * {@code {epochSecond}.M{micros}P{pid}Q{counter}.{host},S={finalSize}}.
 * The counter makes names unique within one instance even when the clock reads the same instant.
 */
final class MaildirNames {

    private final Clock clock;
    private final long pid;
    private final String escapedHost;
    private final AtomicLong counter = new AtomicLong();

    MaildirNames(Clock clock, long pid, String hostname) {
        this.clock = clock;
        this.pid = pid;
        // Maildir convention (djb): '/' -> \057, ':' -> \072 in the host part.
        this.escapedHost = hostname.replace("/", "\\057").replace(":", "\\072");
    }

    String next(long finalSize) {
        Instant now = clock.instant();
        return now.getEpochSecond()
                + ".M" + (now.getNano() / 1000)
                + "P" + pid
                + "Q" + counter.incrementAndGet()
                + "." + escapedHost
                + ",S=" + finalSize;
    }
}
