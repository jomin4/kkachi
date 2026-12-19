package kkachi.queue.transport;

/** Result class of one recipient after a delivery attempt; follows the first digit of the reply (RFC 5321 §4.2.1). */
public enum Outcome {
    SENT,
    DEFERRED,
    BOUNCED
}
