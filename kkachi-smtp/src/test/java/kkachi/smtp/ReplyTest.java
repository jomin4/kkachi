package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReplyTest {

    private static String ascii(byte[] b) {
        return new String(b, StandardCharsets.US_ASCII);
    }

    @Test
    void rendersSingleLine() {
        assertThat(ascii(Reply.of(250, "2.1.0", "Ok").bytes())).isEqualTo("250 2.1.0 Ok\r\n");
    }

    @Test
    void rendersWithoutEnhancedCode() {
        assertThat(ascii(Reply.of(354, null, "End data with <CR><LF>.<CR><LF>").bytes()))
                .isEqualTo("354 End data with <CR><LF>.<CR><LF>\r\n");
    }

    @Test
    void rendersMultiline() {
        assertThat(ascii(Reply.multiline(250, List.of("h", "SIZE 10", "8BITMIME")).bytes()))
                .isEqualTo("250-h\r\n250-SIZE 10\r\n250 8BITMIME\r\n");
    }
}
