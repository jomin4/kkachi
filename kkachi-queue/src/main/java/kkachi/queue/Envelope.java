package kkachi.queue;

import java.time.Instant;
import java.util.List;
import kkachi.queue.RecipientState.Status;
import kkachi.store.BodyType;

/** Queue file metadata for one message. An empty {@code sender} is the null sender (RFC 5321 §4.5.5). */
public record Envelope(String queueId, String sender, Instant arrival, long size, BodyType body,
        int attempts, Instant nextAttempt, List<RecipientState> recipients) {

    public Envelope {
        recipients = List.copyOf(recipients);
    }

    /** Recipients that still need a delivery attempt. */
    public List<RecipientState> unfinished() {
        return recipients.stream()
                .filter(r -> r.status() == Status.PENDING || r.status() == Status.DEFERRED)
                .toList();
    }

    public Envelope with(List<RecipientState> newRecipients, int newAttempts, Instant newNextAttempt) {
        return new Envelope(queueId, sender, arrival, size, body, newAttempts, newNextAttempt, newRecipients);
    }
}
