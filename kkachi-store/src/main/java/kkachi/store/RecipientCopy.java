package kkachi.store;

import kkachi.common.MailAddress;

/**
 * One recipient of a delivery plus the trace headers (complete header lines ending in CRLF,
 * normally a {@code Received:} line) that are written only into that recipient's copy.
 */
public record RecipientCopy(MailAddress recipient, byte[] traceHeaders) {
}
