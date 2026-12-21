package kkachi.smtp;

import java.net.InetAddress;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import kkachi.common.MailAddress;
import kkachi.common.UserDirectory;
import kkachi.common.net.Cidr;

/**
 * Decides whether a RCPT TO recipient is accepted (v0.3 spec section 7.1). This is the
 * open-relay gate: a recipient outside our domains is accepted only from a client in {@code mynetworks}
 * or from a session that has logged in on the submission port (v0.4 spec 7.5).
 */
public final class RecipientPolicy {

    private final Set<String> mydestination;
    private final UserDirectory users;
    private final int recipientLimit;
    private final List<Cidr> mynetworks;

    /**
     * @param mydestination domains we accept mail for; lower-cased and copied here
     * @param mynetworks    clients allowed to relay to other domains (RFC 5321 §3.9.2); empty trusts nobody
     */
    public RecipientPolicy(Set<String> mydestination, UserDirectory users, int recipientLimit,
            List<Cidr> mynetworks) {
        this.mydestination = mydestination.stream()
                .map(d -> d.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.users = users;
        this.recipientLimit = recipientLimit;
        this.mynetworks = List.copyOf(mynetworks);
    }

    /**
     * Checks one recipient; the first matching rule decides.
     *
     * @param acceptedSoFar recipients already accepted in this transaction
     * @param client        the connected peer; {@code null} is never trusted
     */
    public Reply check(MailAddress rcpt, int acceptedSoFar, InetAddress client) {
        // The MTA port has no AUTH, so it never relays for a logged-in user (v0.4 spec 7.6).
        return check(rcpt, acceptedSoFar, client, false);
    }

    /**
     * Checks one recipient; the first matching rule decides.
     *
     * @param acceptedSoFar recipients already accepted in this transaction
     * @param client        the connected peer; {@code null} is never trusted
     * @param authenticated the session has logged in with AUTH (submission port only, v0.4 spec 7.5)
     */
    public Reply check(MailAddress rcpt, int acceptedSoFar, InetAddress client, boolean authenticated) {
        String shown = "<" + rcpt + ">";
        if (acceptedSoFar >= recipientLimit) {
            // RFC 5321 §4.5.3.1.10 (too many recipients), RFC 3463 §3.6 (4.5.3)
            return Reply.of(452, "4.5.3", "Too many recipients");
        }
        boolean local = mydestination.contains(rcpt.domain().toLowerCase(Locale.ROOT));
        // RFC 4954 §1, RFC 6409 §4.3: an authenticated submission client may relay to any domain.
        if (!local && !authenticated && !isTrusted(client)) {
            // RFC 5321 §3.9.2 / §7.1 (relaying refused), RFC 3463 §3.8 (5.7.1)
            return Reply.of(554, "5.7.1", shown + ": Relay access denied");
        }
        // A trusted or authenticated client relaying to a foreign domain gets the same local-part check
        // (RFC 5321 §3.9.2: relay only what we are asked to, no legacy routing tricks).
        String localPart = rcpt.localPart();
        if (localPart.indexOf('%') >= 0 || localPart.indexOf('!') >= 0 || localPart.indexOf('@') >= 0) {
            // RFC 5321 §3.6.1 / Appendix C (legacy relay routing); RFC 3463 §3.2 (5.1.1)
            return Reply.of(550, "5.1.1", shown + ": User unknown");
        }
        if (local && !users.exists(rcpt)) {
            // RFC 5321 §3.3 / §4.2.2 (550 mailbox unavailable), RFC 3463 §3.2 (5.1.1)
            return Reply.of(550, "5.1.1", shown + ": User unknown");
        }
        // RFC 5321 §4.1.1.3 (250 on accepted RCPT), RFC 3463 §3.2 (2.1.5)
        return Reply.of(250, "2.1.5", "Ok");
    }

    private boolean isTrusted(InetAddress client) {
        return client != null && mynetworks.stream().anyMatch(c -> c.contains(client));
    }
}
