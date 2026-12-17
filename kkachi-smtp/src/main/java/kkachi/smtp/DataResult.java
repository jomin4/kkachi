package kkachi.smtp;

/**
 * Outcome of reading a DATA body.
 *
 * @param content dot-unstuffed body without the end marker; only a prefix when {@code tooLarge}
 * @param size number of body bytes after dot-unstuffing (counted even past the limit)
 * @param tooLarge {@code size} exceeded the limit
 * @param bareCrOrLf the body contained a CR not followed by LF, or an LF not preceded by CR
 */
public record DataResult(byte[] content, long size, boolean tooLarge, boolean bareCrOrLf) {}
