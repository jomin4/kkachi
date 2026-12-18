package kkachi.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure helpers for Maildir file names: info suffix, UIDL, size and ordering (spec section 7.2). */
final class MaildirFileNames {

    private static final Pattern SIZE = Pattern.compile(",S=(\\d+)(?=,|$)");
    private static final int UIDL_MAX = 70; // RFC 1939 §7
    private static final int HASHED_UIDL_LENGTH = 40;

    private MaildirFileNames() {}

    /** Maildir info with no flags: base + sep + "2," (spec section 7.1.3). */
    static String withInfo(String name, char sep) {
        return name + sep + "2,";
    }

    /** Strips the last {@code sep + "2,"} and everything after it (spec section 7.2). */
    static String baseName(String name, char sep) {
        int at = name.lastIndexOf(sep + "2,");
        return at < 0 ? name : name.substring(0, at);
    }

    /** RFC 1939 §7: 1 to 70 characters in 0x21..0x7E; otherwise a stable 40-hex SHA-256 prefix. */
    static String uidl(String base) {
        if (isValidUidl(base)) {
            return base;
        }
        return hash(base);
    }

    /**
     * RFC 1939 §7: a UIDL unique within {@code used} (which is updated). The first message keeps
     * {@link #uidl(String)}; a duplicate gets a 40-hex SHA-256 prefix of "folder/fileName", and if
     * that is taken too, of the same text with "#2", "#3", ... appended (deterministic).
     */
    static String uniqueUidl(String base, String folder, String fileName, Set<String> used) {
        String candidate = uidl(base);
        for (int n = 2; !used.add(candidate); n++) {
            String text = folder + "/" + fileName + (n > 2 ? "#" + (n - 1) : "");
            candidate = hash(text);
        }
        return candidate;
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, HASHED_UIDL_LENGTH);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every JRE", e);
        }
    }

    private static boolean isValidUidl(String s) {
        if (s.isEmpty() || s.length() > UIDL_MAX) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    /** The last {@code ,S=digits} (followed by the end or a comma), as in Dovecot's size hint. */
    static OptionalLong sizeFromName(String base) {
        Matcher m = SIZE.matcher(base);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        if (last == null) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(last));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    /** Seconds before the first dot ascending (non-numeric last), then the whole name (spec 7.1.4). */
    static Comparator<String> deliveryOrder() {
        return Comparator.comparingLong(MaildirFileNames::seconds).thenComparing(Comparator.naturalOrder());
    }

    private static long seconds(String name) {
        int dot = name.indexOf('.');
        if (dot <= 0) {
            return Long.MAX_VALUE;
        }
        for (int i = 0; i < dot; i++) {
            if (name.charAt(i) < '0' || name.charAt(i) > '9') {
                return Long.MAX_VALUE;
            }
        }
        try {
            return Long.parseLong(name.substring(0, dot));
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }
}
