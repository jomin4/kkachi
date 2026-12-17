package kkachi.common;

/** Thrown when text is not a syntactically valid {@code local@domain} mail address. */
public final class AddressSyntaxException extends Exception {

    private static final long serialVersionUID = 1L;

    public AddressSyntaxException(String message) {
        super(message);
    }
}
