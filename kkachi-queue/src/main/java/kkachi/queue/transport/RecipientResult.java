package kkachi.queue.transport;

import kkachi.common.MailAddress;

/**
 * What happened to one recipient.
 *
 * @param relay {@code "mx.b.test[127.0.0.1]:25"}, or {@code "none"} when no connection reached the SMTP stage
 * @param reply the first line of the remote reply, or Kkachi's own explanation
 * @param status an RFC 3463 status code such as {@code 5.1.1}
 * @param remoteMta the host whose server produced the reply, or an empty string when Kkachi decided it
 */
public record RecipientResult(
        MailAddress recipient, Outcome outcome, String relay, String reply, String status, String remoteMta) {}
