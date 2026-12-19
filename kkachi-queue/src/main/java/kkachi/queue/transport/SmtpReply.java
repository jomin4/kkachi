package kkachi.queue.transport;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kkachi.common.net.CommandLineReader;
import kkachi.common.net.LineTooLongException;

/** A server reply, possibly several lines long (RFC 5321 §4.2.1). */
public record SmtpReply(int code, List<String> lines) {

    private static final int MAX_LINE = 2048;
    private static final Pattern ENHANCED = Pattern.compile("^(\\d)\\.\\d{1,3}\\.\\d{1,3}(?:\\s.*)?$");

    public SmtpReply {
        lines = List.copyOf(lines);
    }

    /** Reads one complete reply: "250-" lines continue it, a "250 " line ends it. */
    public static SmtpReply read(CommandLineReader in) throws IOException {
        List<String> lines = new ArrayList<>();
        int code = -1;
        while (true) {
            String line;
            try {
                line = in.readLine().orElseThrow(() -> new IOException("connection closed by remote host"));
            } catch (LineTooLongException e) {
                throw new IOException("reply line too long", e);
            }
            if (line.length() < 3
                    || !isDigit(line.charAt(0))
                    || !isDigit(line.charAt(1))
                    || !isDigit(line.charAt(2))
                    || (line.length() > 3 && line.charAt(3) != ' ' && line.charAt(3) != '-')) {
                throw new IOException("malformed reply: " + line);
            }
            if (code < 0) {
                code = Integer.parseInt(line.substring(0, 3));
            }
            lines.add(line);
            if (line.length() == 3 || line.charAt(3) == ' ') {
                return new SmtpReply(code, lines);
            }
        }
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** The first line, for example {@code 550 5.1.1 <x>: User unknown}. */
    public String firstLine() {
        return lines.get(0);
    }

    /** RFC 3463 code in the first line, only when its class matches the reply code (RFC 2034). */
    public Optional<String> enhancedStatus() {
        String first = firstLine();
        String text = first.length() > 4 ? first.substring(4) : "";
        Matcher m = ENHANCED.matcher(text);
        if (!m.matches() || Integer.parseInt(m.group(1)) != code / 100) {
            return Optional.empty();
        }
        int end = text.indexOf(' ');
        return Optional.of(end < 0 ? text : text.substring(0, end));
    }

    /** The enhanced status, or {@code 5.0.0} / {@code 4.0.0} / {@code 2.0.0} from the reply class. */
    public String statusOrDefault() {
        return enhancedStatus().orElse((code / 100) + ".0.0");
    }
}
