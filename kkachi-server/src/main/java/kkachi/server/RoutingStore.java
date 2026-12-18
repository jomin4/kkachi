package kkachi.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import kkachi.common.UserDirectory;
import kkachi.queue.Envelope;
import kkachi.queue.QueueStore;
import kkachi.queue.RecipientState;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import kkachi.store.RecipientCopy;

/**
 * Splits one accepted message between local mailboxes and the outgoing queue (spec section 7.2).
 * Recipients in {@code mydestination} go to the Maildir store; all others become one queue entry.
 * Either both parts are stored or neither is visible, so SMTP answers 250 only when everything is safe.
 */
final class RoutingStore implements MailStore {

    private static final Logger LOG = Logger.getLogger("smtpd");

    private final Set<String> mydestination;
    private final UserDirectory users;
    private final MailStore maildir;
    private final QueueStore queue;
    private final Runnable onQueued;
    private final Clock clock;

    /**
     * @param mydestination our domains; compared without case
     * @param onQueued      called after a queue entry was committed, for example to wake the queue manager
     */
    RoutingStore(Set<String> mydestination, UserDirectory users, MailStore maildir, QueueStore queue,
            Runnable onQueued, Clock clock) {
        this.mydestination = mydestination.stream()
                .map(d -> d.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.users = users;
        this.maildir = maildir;
        this.queue = queue;
        this.onQueued = onQueued;
        this.clock = clock;
    }

    /**
     * Stores the local copies and queues the rest.
     *
     * @return the Maildir paths of the local copies (the queue entry has no per-recipient file); empty if
     *     every recipient was queued or dropped
     */
    @Override
    public List<Path> deliver(Delivery delivery) throws MailStoreException {
        List<RecipientCopy> local = new ArrayList<>();
        List<RecipientCopy> remote = new ArrayList<>();
        for (RecipientCopy copy : delivery.copies()) {
            if (!mydestination.contains(copy.recipient().domain().toLowerCase(Locale.ROOT))) {
                remote.add(copy);
            } else if (users.exists(copy.recipient())) {
                local.add(copy);
            } else {
                // SMTP already refuses unknown local users (550), so only bounces get here: their
                // sender may be any address a mynetworks client typed (spec 9.3). Drop, do not loop.
                LOG.warning(": " + delivery.queueId() + ": dropping mail for unknown local user <"
                        + copy.recipient() + ">");
            }
        }

        // Spec 7.2 step 1: the queue part goes to tmp/ first, invisible to the queue manager.
        QueueStore.Prepared prepared = remote.isEmpty() ? null : prepareQueue(delivery, remote);

        // Step 2: local copies, all or nothing (v0.1).
        List<Path> stored = List.of();
        if (!local.isEmpty()) {
            try {
                stored = maildir.deliver(new Delivery(delivery.reversePath(), local, delivery.message(),
                        delivery.sessionTag(), delivery.queueId(), delivery.sharedTraceHeaders(),
                        delivery.bodyType()));
            } catch (MailStoreException | RuntimeException e) {
                // Do not leave the prepared queue part in tmp/ until the next restart.
                if (prepared != null) {
                    prepared.rollback();
                }
                throw e;
            }
        }

        // Step 3: make the queue entry visible.
        if (prepared != null) {
            try {
                prepared.commit();
            } catch (IOException | RuntimeException e) {
                // No 250 was sent, so the client sends again (RFC 5321 §6.1): a duplicate local copy
                // would be worse than none, so take back what step 2 stored.
                MailStoreException failure = new MailStoreException("could not queue message: " + e.getMessage(), e);
                for (Path p : stored) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException | RuntimeException del) {
                        LOG.warning(": " + delivery.queueId() + ": could not remove local copy " + p.getFileName()
                                + " after queue failure: " + del.getMessage());
                        failure.addSuppressed(del);
                    }
                }
                prepared.rollback();
                throw failure;
            }
            onQueued.run();
        }
        return stored;
    }

    private QueueStore.Prepared prepareQueue(Delivery delivery, List<RecipientCopy> remote)
            throws MailStoreException {
        // RFC 5321 §4.4: "for <rcpt>" names one mailbox, so it is kept only for a single queued recipient;
        // otherwise the shared header without "for" goes in front of the one queued body.
        byte[] trace = remote.size() == 1 ? remote.get(0).traceHeaders() : delivery.sharedTraceHeaders();
        byte[] body = new byte[trace.length + delivery.message().length];
        System.arraycopy(trace, 0, body, 0, trace.length);
        System.arraycopy(delivery.message(), 0, body, trace.length, delivery.message().length);
        List<RecipientState> recipients = new ArrayList<>();
        for (RecipientCopy copy : remote) {
            recipients.add(RecipientState.pending(copy.recipient()));
        }
        Instant now = clock.instant();
        Envelope envelope = new Envelope(delivery.queueId(), delivery.reversePath(), now, body.length,
                delivery.bodyType(), 0, now, recipients);
        try {
            return queue.prepare(envelope, body);
        } catch (IOException | RuntimeException e) {
            throw new MailStoreException("could not queue message: " + e.getMessage(), e);
        }
    }
}
