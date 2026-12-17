package kkachi.smtp;

import java.util.ArrayList;
import java.util.List;
import kkachi.common.MailAddress;

/** The mail transaction in progress: sender and accepted recipients (RFC 5321 §3.3). */
final class Transaction {

    private String reversePath;
    private final List<MailAddress> recipients = new ArrayList<>();

    boolean isOpen() {
        return reversePath != null;
    }

    void begin(String reversePath) {
        this.reversePath = reversePath;
        recipients.clear();
    }

    void reset() {
        reversePath = null;
        recipients.clear();
    }

    void addRecipient(MailAddress recipient) {
        recipients.add(recipient);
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
