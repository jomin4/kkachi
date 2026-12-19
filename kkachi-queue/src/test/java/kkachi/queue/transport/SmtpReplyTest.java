package kkachi.queue.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import kkachi.common.net.CommandLineReader;
import org.junit.jupiter.api.Test;

class SmtpReplyTest {

    private static SmtpReply parse(String wire) throws IOException {
        var in = new ByteArrayInputStream(wire.getBytes(StandardCharsets.US_ASCII));
        return SmtpReply.read(new CommandLineReader(in, 2048));
    }

    @Test
    void multiline() throws IOException {
        SmtpReply r = parse("250-mx.b.test\r\n250-8BITMIME\r\n250 SIZE 1000\r\n");
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.lines()).hasSize(3);
        assertThat(r.firstLine()).isEqualTo("250-mx.b.test");
    }

    @Test
    void enhancedStatus() throws IOException {
        SmtpReply r = parse("550 5.1.1 <x>: User unknown\r\n");
        assertThat(r.enhancedStatus()).contains("5.1.1");
        assertThat(r.statusOrDefault()).isEqualTo("5.1.1");
    }

    @Test
    void noEnhancedStatus() throws IOException {
        SmtpReply r = parse("550 no such user\r\n");
        assertThat(r.enhancedStatus()).isEmpty();
        assertThat(r.statusOrDefault()).isEqualTo("5.0.0");
    }

    @Test
    void mismatchedClassIgnored() throws IOException {
        SmtpReply r = parse("451 5.1.1 x\r\n");
        assertThat(r.enhancedStatus()).isEmpty();
        assertThat(r.statusOrDefault()).isEqualTo("4.0.0");
    }

    @Test
    void garbageIsIOException() {
        assertThatThrownBy(() -> parse("hello\r\n")).isInstanceOf(IOException.class);
    }
}
