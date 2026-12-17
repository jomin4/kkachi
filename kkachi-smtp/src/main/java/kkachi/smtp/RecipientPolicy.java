package kkachi.smtp;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import kkachi.common.MailAddress;
import kkachi.common.UserDirectory;

/**
 * Decides whether a RCPT TO recipient is accepted (spec section 8.4, rules 2-6). This is the
 * open-relay gate: a recipient outside our domains is never accepted.
 */
public final class RecipientPolicy {

    private final Set<String> mydestination;
    private final UserDirectory users;
    private final int recipientLimit;

    /** @param mydestination domains we accept mail for; lower-cased and copied here */
    public RecipientPolicy(Set<String> mydestination, UserDirectory users, int recipientLimit) {
        this.mydestination = mydestination.stream()
                .map(d -> d.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.users = users;
        this.recipientLimit = recipientLimit;
    }

    /**
     * Checks one recipient; the first matching rule decides.
     *
     * @param acceptedSoFar recipients already accepted in this transaction
     */
    public Reply check(MailAddress rcpt, int acceptedSoFar) {
        String shown = "<" + rcpt + ">";
        if (acceptedSoFar >= recipientLimit) {
            // RFC 5321 §4.5.3.1.10 (too many recipients), RFC 3463 §3.5 (4.5.3)
            return Reply.of(452, "4.5.3", "Too many recipients");
        }
        if (!mydestination.contains(rcpt.domain().toLowerCase(Locale.ROOT))) {
            // RFC 5321 §3.9.2 / §7.1 (relaying refused), RFC 3463 §3.8 (5.7.1)
            return Reply.of(554, "5.7.1", shown + ": Relay access denied");
        }
        String local = rcpt.localPart();
        if (local.indexOf('%') >= 0 || local.indexOf('!') >= 0 || local.indexOf('@') >= 0) {
            // RFC 5321 §3.6.1 / Appendix C (legacy relay routing); RFC 3463 §3.2 (5.1.1)
            return Reply.of(550, "5.1.1", shown + ": User unknown");
        }
        if (!users.exists(rcpt)) {
            // RFC 5321 §3.3 / §4.2.2 (550 mailbox unavailable), RFC 3463 §3.2 (5.1.1)
            return Reply.of(550, "5.1.1", shown + ": User unknown");
        }
        // RFC 5321 §4.1.1.3 (250 on accepted RCPT), RFC 3463 §3.2 (2.1.5)
        return Reply.of(250, "2.1.5", "Ok");
    }
}
