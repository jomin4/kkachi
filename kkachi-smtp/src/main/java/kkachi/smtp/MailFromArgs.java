package kkachi.smtp;

import java.util.OptionalLong;
import kkachi.store.BodyType;

/**
 * Parsed arguments of {@code MAIL}.
 *
 * @param reversePath the text inside the angle brackets; empty for the null sender
 * @param size declared message size (RFC 1870), if any
 * @param body {@code BODY=} value (RFC 6152); {@link BodyType#SEVEN_BIT} when absent
 */
public record MailFromArgs(String reversePath, OptionalLong size, BodyType body) {}
