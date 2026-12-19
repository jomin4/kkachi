package kkachi.queue;

import kkachi.common.MailAddress;

/** Delivery progress of one recipient inside an {@link Envelope}. */
public record RecipientState(MailAddress address, Status status, int attempts, String relay, String lastReply) {

    public enum Status { PENDING, DEFERRED, SENT, BOUNCED }

    /** A recipient that has not been tried yet: relay {@code -}, empty reply. */
    public static RecipientState pending(MailAddress address) {
        return new RecipientState(address, Status.PENDING, 0, "-", "");
    }
}
