package kkachi.queue.transport;

import java.util.List;

/** Hands one message to the next hop. */
public interface Transport {

    /**
     * Attempts delivery of one message to one domain.
     *
     * @return one result per recipient, in the order of {@code request.recipients()}
     */
    List<RecipientResult> deliver(DeliveryRequest request) throws InterruptedException;
}
