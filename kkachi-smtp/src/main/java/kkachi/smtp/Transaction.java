package kkachi.smtp;

import java.util.ArrayList;
import java.util.List;
import kkachi.common.MailAddress;
import kkachi.store.BodyType;

/** The mail transaction in progress: sender and accepted recipients (RFC 5321 §3.3). */
final class Transaction {

    private String reversePath;
    private BodyType bodyType = BodyType.SEVEN_BIT;
    private final List<MailAddress> recipients = new ArrayList<>();

    boolean isOpen() {
        return reversePath != null;
    }

    void begin(String reversePath, BodyType bodyType) {
        this.reversePath = reversePath;
        this.bodyType = bodyType;
        recipients.clear();
    }

    void reset() {
        reversePath = null;
        bodyType = BodyType.SEVEN_BIT;
        recipients.clear();
    }

    /** Adds an accepted recipient; a repeat of the same address (by key) is ignored, so it gets one copy. */
    void addRecipient(MailAddress recipient) {
        String key = recipient.key();
        if (recipients.stream().noneMatch(r -> r.key().equals(key))) {
            recipients.add(recipient);
        }
    }

    BodyType bodyType() {
        return bodyType;
    }

    String reversePath() {
        return reversePath;
    }

    List<MailAddress> recipients() {
        return List.copyOf(recipients);
    }

    int acceptedCount() {
        return recipients.size();
    }
}
