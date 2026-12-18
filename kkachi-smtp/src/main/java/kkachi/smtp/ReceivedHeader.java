package kkachi.smtp;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import kkachi.common.MailAddress;

/** Builds the Received trace header, one per recipient, or shared when rcpt is null (RFC 5321 §4.4, spec section 8.6). */
final class ReceivedHeader {

    private ReceivedHeader() {}

    static String build(String helo, String clientIp, String hostname, boolean esmtp,
            String queueId, MailAddress rcpt, ZonedDateTime now) {
        // RFC 3848: ESMTP after EHLO, SMTP after HELO. Folded lines continue with CRLF + TAB.
        // A null rcpt gives the shared header used for relayed mail: no "for" clause, because it is
        // sent to many recipients (RFC 5321 §4.4: the "for" clause is optional and names one mailbox).
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(now);
        String head = "Received: from " + helo + " ([" + clientIp + "])\r\n"
                + "\tby " + hostname + " (Kkachi) with " + (esmtp ? "ESMTP" : "SMTP")
                + " id " + queueId;
        if (rcpt == null) {
            return head + "; " + date + "\r\n";
        }
        return head + "\r\n\tfor <" + rcpt.localPart() + "@" + rcpt.domain() + ">; " + date + "\r\n";
    }
}
