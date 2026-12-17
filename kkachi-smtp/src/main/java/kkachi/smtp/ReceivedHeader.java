package kkachi.smtp;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import kkachi.common.MailAddress;

/** Builds the Received trace header, one per recipient (RFC 5321 §4.4, spec section 8.6). */
final class ReceivedHeader {

    private ReceivedHeader() {}

    static String build(String helo, String clientIp, String hostname, boolean esmtp,
            String queueId, MailAddress rcpt, ZonedDateTime now) {
        // RFC 3848: ESMTP after EHLO, SMTP after HELO. Folded lines continue with CRLF + TAB.
        return "Received: from " + helo + " ([" + clientIp + "])\r\n"
                + "\tby " + hostname + " (Kkachi) with " + (esmtp ? "ESMTP" : "SMTP")
                + " id " + queueId + "\r\n"
                + "\tfor <" + rcpt.localPart() + "@" + rcpt.domain() + ">; "
                + DateTimeFormatter.RFC_1123_DATE_TIME.format(now) + "\r\n";
    }
}
