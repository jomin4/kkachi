package kkachi.common.net;

/** A command line exceeded the protocol's maximum line length. */
public class LineTooLongException extends Exception {

    private static final long serialVersionUID = 1L;

    public LineTooLongException() {
        super("command line too long");
    }
}
