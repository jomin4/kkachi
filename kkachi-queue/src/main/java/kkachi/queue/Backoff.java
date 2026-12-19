package kkachi.queue;

import java.time.Duration;

/** Retry spacing: min(maximal, minimal * 2^(attempts-1)), computed without overflow. */
public final class Backoff {
    private Backoff() {
    }

    public static Duration delay(int attempts, Duration minimal, Duration maximal) {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be >= 1");
        }
        Duration d = minimal;
        for (int i = 1; i < attempts; i++) {
            if (d.compareTo(maximal) >= 0) {
                break;
            }
            d = d.multipliedBy(2);
        }
        return d.compareTo(maximal) > 0 ? maximal : d;
    }
}
