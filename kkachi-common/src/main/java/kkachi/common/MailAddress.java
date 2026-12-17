package kkachi.common;

import java.util.Locale;

/**
 * A mail address without angle brackets. Case is kept as received; always compare and look up
 * through {@link #key()}.
 */
public record MailAddress(String localPart, String domain) {

    /** RFC 5321 §4.5.3.1.1: local-part is at most 64 octets. */
    private static final int MAX_LOCAL_PART = 64;
    /** RFC 5321 §4.5.3.1.2: domain is at most 255 octets. */
    private static final int MAX_DOMAIN = 255;
    /** RFC 5322 §3.2.3 atext, besides ASCII letters and digits. */
    private static final String ATEXT_SPECIALS = "!#$%&'*+-/=?^_`{|}~";

    /**
     * Parses {@code local@domain}. Quoted local-parts and address literals are rejected
     * (a deliberate simplification, see spec section 8.4).
     */
    public static MailAddress parse(String text) throws AddressSyntaxException {
        int at = text.lastIndexOf('@');
        if (at < 0) {
            throw new AddressSyntaxException("missing '@'");
        }
        String local = text.substring(0, at);
        String domain = text.substring(at + 1);
        checkLocalPart(local);
        checkDomain(domain);
        return new MailAddress(local, domain);
    }

    private static void checkLocalPart(String local) throws AddressSyntaxException {
        if (local.isEmpty()) {
            throw new AddressSyntaxException("empty local part");
        }
        if (local.length() > MAX_LOCAL_PART) {
            throw new AddressSyntaxException("local part too long");
        }
        // RFC 5322 §3.2.3 dot-atom: atoms separated by single dots, none empty.
        for (String atom : local.split("\\.", -1)) {
            if (atom.isEmpty()) {
                throw new AddressSyntaxException("empty atom in local part");
            }
            for (int i = 0; i < atom.length(); i++) {
                if (!isAtext(atom.charAt(i))) {
                    throw new AddressSyntaxException("illegal character in local part");
                }
            }
        }
    }

    private static void checkDomain(String domain) throws AddressSyntaxException {
        if (domain.isEmpty()) {
            throw new AddressSyntaxException("empty domain");
        }
        if (domain.length() > MAX_DOMAIN) {
            throw new AddressSyntaxException("domain too long");
        }
        for (String label : domain.split("\\.", -1)) {
            if (label.isEmpty() || label.startsWith("-") || label.endsWith("-")) {
                throw new AddressSyntaxException("bad domain label");
            }
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                if (!isAlnum(c) && c != '-') {
                    throw new AddressSyntaxException("illegal character in domain");
                }
            }
        }
    }

    private static boolean isAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isAtext(char c) {
        return isAlnum(c) || ATEXT_SPECIALS.indexOf(c) >= 0;
    }

    /** Lower-cased {@code local@domain}, used for all comparisons and lookups. */
    public String key() {
        return (localPart + "@" + domain).toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return localPart + "@" + domain;
    }
}
