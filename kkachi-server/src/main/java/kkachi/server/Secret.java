package kkachi.server;

import java.util.Arrays;

/**
 * A secret setting such as the keystore password (spec 6.3). It never prints itself: {@link #toString()}
 * is {@code ***}, so a config record or a log line that includes it shows no password.
 */
public final class Secret {

    private static final Secret EMPTY = new Secret(new char[0]);

    private final char[] value;

    private Secret(char[] value) {
        this.value = value;
    }

    public static Secret of(String text) {
        return text.isEmpty() ? EMPTY : new Secret(text.toCharArray());
    }

    public boolean isEmpty() {
        return value.length == 0;
    }

    /** A fresh copy; the caller should clear it ({@code Arrays.fill(c, '\0')}) after use. */
    public char[] chars() {
        return value.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Secret other && Arrays.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(value);
    }

    @Override
    public String toString() {
        return "***";
    }
}
