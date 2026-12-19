package kkachi.common.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MessageWriterTest {

    private static String write(String content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            MessageWriter.write(new ByteArrayInputStream(
                    content.getBytes(StandardCharsets.ISO_8859_1)), out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    @Test
    void stuffsDotsAndNormalizesLf() {
        assertThat(write("Subject: x\n\n.hidden\r\n..two\r\nlast"))
                .isEqualTo("Subject: x\r\n\r\n..hidden\r\n...two\r\nlast\r\n.\r\n");
    }

    @Test
    void emptyMessage() {
        assertThat(write("")).isEqualTo(".\r\n");
    }

    @Test
    void keepsCrlfAndBareCrInside() {
        assertThat(write("a\r\nb\rc\r\n")).isEqualTo("a\r\nb\rc\r\n.\r\n");
    }
}
