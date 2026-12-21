package kkachi.smtp;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import kkachi.common.MailAddress;

/** Builds the Received trace header, one per recipient, or shared when rcpt is null (RFC 5321 §4.4, spec section 8.6). */
final class ReceivedHeader {

    private ReceivedHeader() {}

    /**
     * The "with" protocol keyword (RFC 3848 §2, spec 7.7): ESMTP, plus "S" after STARTTLS and "A" after AUTH.
     * HELO is always SMTP, since STARTTLS and AUTH are EHLO extensions and RFC 3848 has no "SMTPS".
     */
    static String withKeyword(boolean ehlo, boolean tls, boolean authenticated) {
        if (!ehlo) {
            return "SMTP";
        }
        return "ESMTP" + (tls ? "S" : "") + (authenticated ? "A" : "");
    }

    static String build(String helo, String clientIp, String hostname, String with,
            String queueId, MailAddress rcpt, ZonedDateTime now) {
        // RFC 3848: "with" is the keyword from withKeyword. Folded lines continue with CRLF + TAB.
        // A null rcpt gives the shared header used for relayed mail: no "for" clause, because it is
        // sent to many recipients (RFC 5321 §4.4: the "for" clause is optional and names one mailbox).
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(now);
        String head = "Received: from " + helo + " ([" + clientIp + "])\r\n"
                + "\tby " + hostname + " (Kkachi) with " + with
                + " id " + queueId;
        if (rcpt == null) {
            return head + "; " + date + "\r\n";
        }
        return head + "\r\n\tfor <" + rcpt.localPart() + "@" + rcpt.domain() + ">; " + date + "\r\n";
    }
}
