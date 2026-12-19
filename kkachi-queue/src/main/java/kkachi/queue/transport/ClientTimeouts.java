package kkachi.queue.transport;

import java.time.Duration;

/** Client-side time limits (RFC 5321 §4.5.3.2). */
public record ClientTimeouts(
        Duration connect,
        Duration greeting,
        Duration mailRcpt,
        Duration dataInit,
        Duration dataBlock,
        Duration dataEnd) {

    /** The minimums suggested by RFC 5321 §4.5.3.2. */
    public static ClientTimeouts rfc5321() {
        return new ClientTimeouts(
                Duration.ofMinutes(5),
                Duration.ofMinutes(5),
                Duration.ofMinutes(5),
                Duration.ofMinutes(2),
                Duration.ofMinutes(3),
                Duration.ofMinutes(10));
    }

    /** The same limit everywhere; handy in tests. */
    public static ClientTimeouts uniform(Duration d) {
        return new ClientTimeouts(d, d, d, d, d, d);
    }
}
