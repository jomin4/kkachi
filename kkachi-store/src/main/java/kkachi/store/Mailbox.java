package kkachi.store;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.List;

/** An open, locked mailbox. The lock is released by {@link #commit} or {@link #close}. */
public interface Mailbox extends AutoCloseable {

    /** Listing snapshot; index 0 is message number 1. It never changes during the session. */
    List<MailboxMessage> messages();

    /** How many files this open moved from new/ to cur/. */
    int movedToCur();

    InputStream openContent(MailboxMessage m) throws IOException;

    /** Deletes the given messages, releases the lock, and returns how many could not be removed. */
    int commit(Collection<MailboxMessage> toDelete);

    /** Releases the lock without deleting anything. Safe to call repeatedly and after commit. */
    @Override
    void close();
}
