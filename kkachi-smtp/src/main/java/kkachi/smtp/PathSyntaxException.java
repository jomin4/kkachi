package kkachi.smtp;

/** A MAIL or RCPT argument could not be parsed. */
public class PathSyntaxException extends Exception {

    private static final long serialVersionUID = 1L;

    /** Why parsing failed. */
    public enum Kind {
        /** Malformed path or parameter (reply 501). */
        SYNTAX,
        /** Well-formed but unsupported parameter (reply 555). */
        UNKNOWN_PARAMETER
    }

    private final Kind kind;

    public PathSyntaxException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public PathSyntaxException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
