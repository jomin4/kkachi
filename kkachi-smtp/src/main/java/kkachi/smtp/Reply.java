package kkachi.smtp;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * An SMTP reply.
 *
 * @param code three-digit reply code
 * @param enhanced enhanced status code such as {@code 2.1.0}, or {@code null} for none
 * @param lines reply text lines
 */
public record Reply(int code, String enhanced, List<String> lines) {

    public static Reply of(int code, String enhanced, String text) {
        return new Reply(code, enhanced, List.of(text));
    }

    /** A multi-line reply without enhanced codes (used for EHLO). */
    public static Reply multiline(int code, List<String> lines) {
        return new Reply(code, null, List.copyOf(lines));
    }

    /** RFC 5321 §4.2.1: all lines but the last use "code-", the last uses "code ". */
    public byte[] bytes() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            sb.append(code).append(i < lines.size() - 1 ? '-' : ' ');
            if (enhanced != null) {
                sb.append(enhanced).append(' ');
            }
            sb.append(lines.get(i)).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }
}
