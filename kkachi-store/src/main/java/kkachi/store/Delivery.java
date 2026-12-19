package kkachi.store;

import java.util.List;

/**
 * One accepted message for all its local recipients.
 *
 * @param reversePath the sender without angle brackets; empty string for the null sender
 * @param copies      one entry per recipient, in delivery order
 * @param message     the message bytes exactly as received
 * @param sessionTag  short session label used only in log lines, for example {@code c12}
 * @param queueId     the queue id announced in the {@code 250 ... queued as} reply
 * @param sharedTraceHeaders one {@code Received:} header without a {@code for} clause, ending in CRLF (RFC 5321 §4.4)
 * @param bodyType    the {@code BODY=} value of {@code MAIL FROM} (RFC 6152)
 */
public record Delivery(String reversePath, List<RecipientCopy> copies, byte[] message, String sessionTag,
        String queueId, byte[] sharedTraceHeaders, BodyType bodyType) {
}
