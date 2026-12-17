package kkachi.store;

/** Thrown when a delivery could not be stored. No copy of the message is left behind. */
public final class MailStoreException extends Exception {

    private static final long serialVersionUID = 1L;

    public MailStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
