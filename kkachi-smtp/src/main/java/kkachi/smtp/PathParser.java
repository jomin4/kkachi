package kkachi.smtp;

import java.util.Locale;
import java.util.OptionalLong;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.store.BodyType;

/** Parses the arguments of MAIL and RCPT (RFC 5321 §4.1.1.2, §4.1.1.3). */
public final class PathParser {

    private PathParser() {}

    /** Parses {@code FROM:<path> [SIZE=n] [BODY=7BIT|8BITMIME]}. */
    public static MailFromArgs parseMailFrom(String arg) throws PathSyntaxException {
        String[] parts = splitPath(arg, "FROM:");
        String path = stripRoute(parts[0]);
        if (!path.isEmpty()) {
            parseAddress(path);
        }
        OptionalLong size = OptionalLong.empty();
        BodyType body = BodyType.SEVEN_BIT;
        for (String param : parts[1].trim().split("\\s+")) {
            if (param.isEmpty()) {
                continue;
            }
            int eq = param.indexOf('=');
            String name = (eq < 0 ? param : param.substring(0, eq)).toUpperCase(Locale.ROOT);
            String value = eq < 0 ? "" : param.substring(eq + 1);
            switch (name) {
                case "SIZE" -> size = OptionalLong.of(parseSize(value));
                case "BODY" -> {
                    // RFC 6152 §2: keep the value so relaying can pass it on
                    try {
                        body = BodyType.fromKeyword(value);
                    } catch (IllegalArgumentException e) {
                        throw new PathSyntaxException(
                                PathSyntaxException.Kind.UNKNOWN_PARAMETER, "unsupported BODY value");
                    }
                }
                default -> throw new PathSyntaxException(
                        PathSyntaxException.Kind.UNKNOWN_PARAMETER, "unknown parameter " + name);
            }
        }
        return new MailFromArgs(path, size, body);
    }

    /** Parses {@code TO:<path>}; the source route is dropped, bare {@code postmaster} is expanded. */
    public static MailAddress parseRcptTo(String arg, String defaultDomain) throws PathSyntaxException {
        String[] parts = splitPath(arg, "TO:");
        if (!parts[1].isBlank()) {
            throw new PathSyntaxException(
                    PathSyntaxException.Kind.UNKNOWN_PARAMETER, "RCPT parameters are not supported");
        }
        String path = stripRoute(parts[0]);
        if (path.isEmpty()) {
            throw new PathSyntaxException(PathSyntaxException.Kind.SYNTAX, "empty recipient");
        }
        // RFC 5321 §4.1.1.3: <Postmaster> without a domain is accepted, case-insensitively.
        if (path.equalsIgnoreCase("postmaster")) {
            return new MailAddress(path, defaultDomain);
        }
        return parseAddress(path);
    }

    /** Returns {path inside brackets, text after the closing bracket}. */
    private static String[] splitPath(String arg, String keyword) throws PathSyntaxException {
        if (arg.length() < keyword.length()
                || !arg.substring(0, keyword.length()).equalsIgnoreCase(keyword)) {
            throw new PathSyntaxException(PathSyntaxException.Kind.SYNTAX, "expected " + keyword);
        }
        int i = keyword.length();
        while (i < arg.length() && arg.charAt(i) == ' ') {
            i++;
        }
        if (i >= arg.length() || arg.charAt(i) != '<') {
            throw new PathSyntaxException(PathSyntaxException.Kind.SYNTAX, "expected '<'");
        }
        int close = arg.indexOf('>', i);
        if (close < 0) {
            throw new PathSyntaxException(PathSyntaxException.Kind.SYNTAX, "missing '>'");
        }
        return new String[] {arg.substring(i + 1, close), arg.substring(close + 1)};
    }

    /** RFC 5321 Appendix C: drop an obsolete source route {@code @a,@b:}. */
    private static String stripRoute(String path) {
        if (path.startsWith("@")) {
            int colon = path.indexOf(':');
            if (colon >= 0) {
                return path.substring(colon + 1);
            }
        }
        return path;
    }

    private static MailAddress parseAddress(String text) throws PathSyntaxException {
        try {
            return MailAddress.parse(text);
        } catch (AddressSyntaxException e) {
            throw new PathSyntaxException(PathSyntaxException.Kind.SYNTAX, "bad address", e);
        }
    }

    private static long parseSize(String value) throws PathSyntaxException {
        if (value.isEmpty() || value.length() > 18 || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new PathSyntaxException(PathSyntaxException.Kind.SYNTAX, "bad SIZE value");
        }
        return Long.parseLong(value);
    }
}
