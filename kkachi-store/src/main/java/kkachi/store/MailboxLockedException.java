package kkachi.store;

/** Thrown when the mailbox is already open in another session (spec section 7.1.1). */
public final class MailboxLockedException extends Exception {

    private static final long serialVersionUID = 1L;

    public MailboxLockedException(String message) {
        super(message);
    }
}
