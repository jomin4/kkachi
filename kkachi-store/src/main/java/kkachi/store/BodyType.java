package kkachi.store;

import java.util.Locale;

/** Body encoding declared by the sender in {@code MAIL FROM ... BODY=} (RFC 6152 §2). */
public enum BodyType {
    SEVEN_BIT("7BIT"),
    EIGHT_BIT_MIME("8BITMIME");

    private final String keyword;

    BodyType(String keyword) {
        this.keyword = keyword;
    }

    /** The SMTP parameter value, for example {@code 8BITMIME}. */
    public String keyword() {
        return keyword;
    }

    /** Parses a {@code BODY=} value, ignoring case; throws IllegalArgumentException if unknown. */
    public static BodyType fromKeyword(String value) {
        String v = value.toUpperCase(Locale.ROOT);
        for (BodyType t : values()) {
            if (t.keyword.equals(v)) {
                return t;
            }
        }
        throw new IllegalArgumentException("unknown BODY value: " + value);
    }
}
