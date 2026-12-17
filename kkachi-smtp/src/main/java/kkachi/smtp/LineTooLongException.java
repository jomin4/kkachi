package kkachi.smtp;

/** A command line exceeded the 512-byte limit (RFC 5321 §4.5.3.1.4). */
public class LineTooLongException extends Exception {

    private static final long serialVersionUID = 1L;

    public LineTooLongException() {
        super("command line too long");
    }
}
