package kkachi.queue;

import java.time.Duration;

/**
 * Queue manager settings (spec section 6.2). No production minimums are enforced, so tests may use
 * milliseconds; only values that would make the scheduler spin or hang are rejected.
 *
 * @param myhostname      name used in bounce messages ({@code Reporting-MTA}, {@code From})
 * @param minimalBackoff  first retry spacing; must be positive ({@link Backoff} doubles it)
 * @param maximalBackoff  upper bound of the retry spacing
 * @param maximalLifetime how long a message may stay queued before it is bounced (zero is allowed)
 * @param runDelay        longest time between two queue scans; must be positive
 * @param processLimit    deliveries in progress at the same time; at least 1
 * @param hopcountLimit   {@code Received:} header count at which a message is bounced as a loop
 */
public record QueueConfig(String myhostname, Duration minimalBackoff, Duration maximalBackoff,
        Duration maximalLifetime, Duration runDelay, int processLimit, int hopcountLimit) {

    public QueueConfig {
        if (minimalBackoff.isNegative() || minimalBackoff.isZero()) {
            throw new IllegalArgumentException("minimal backoff must be positive");
        }
        if (runDelay.isNegative() || runDelay.isZero()) {
            throw new IllegalArgumentException("queue run delay must be positive");
        }
        if (processLimit < 1) {
            throw new IllegalArgumentException("process limit must be at least 1");
        }
    }
}
