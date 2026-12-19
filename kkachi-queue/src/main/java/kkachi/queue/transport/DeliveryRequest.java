package kkachi.queue.transport;

import java.util.List;
import kkachi.common.MailAddress;
import kkachi.store.BodyType;

/**
 * One message for one domain.
 *
 * @param sender envelope sender; empty for a bounce (null reverse-path, RFC 5321 §4.5.5)
 * @param message the raw message, without dot-stuffing
 */
public record DeliveryRequest(
        String queueId, String sender, String domain, List<MailAddress> recipients, BodyType body, byte[] message) {

    public DeliveryRequest {
        recipients = List.copyOf(recipients);
    }
}
