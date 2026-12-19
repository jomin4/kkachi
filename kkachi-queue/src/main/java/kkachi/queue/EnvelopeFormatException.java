package kkachi.queue;

/** Thrown when an envelope file is malformed. */
public class EnvelopeFormatException extends Exception {
    private static final long serialVersionUID = 1L;

    public EnvelopeFormatException(String message) {
        super(message);
    }

    public EnvelopeFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
