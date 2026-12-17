package kkachi.smtp;

import java.util.OptionalLong;

/**
 * Parsed arguments of {@code MAIL}.
 *
 * @param reversePath the text inside the angle brackets; empty for the null sender
 * @param size declared message size (RFC 1870), if any
 */
public record MailFromArgs(String reversePath, OptionalLong size) {}
