package kkachi.store;

import kkachi.common.MailAddress;

/** Opens a user's mailbox for reading (spec section 7.1). */
public interface MailboxStore {

    /** Locks the mailbox, moves new/ to cur/ and takes the listing snapshot. */
    Mailbox open(MailAddress user) throws MailboxLockedException, MailStoreException;
}
