package kkachi.common;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/** Queue id generator: upper-case hex of the epoch second plus a counter (spec section 8.5). */
public final class QueueIds {

    private static final AtomicLong COUNTER = new AtomicLong();

    private QueueIds() {}

    public static String next() {
        return String.format("%X%04X", Instant.now().getEpochSecond(), COUNTER.getAndIncrement() & 0xFFFF);
    }
}
