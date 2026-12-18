package kkachi.common.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CommandLineReaderTest {

    private static CommandLineReader reader(String s) {
        return new CommandLineReader(new ByteArrayInputStream(s.getBytes(StandardCharsets.US_ASCII)), 512);
    }

    @Test
    void acceptsCrlfAndBareLf() throws Exception {
        CommandLineReader r = reader("NOOP\r\nQUIT\n");
        assertThat(r.readLine()).contains("NOOP");
        assertThat(r.readLine()).contains("QUIT");
        assertThat(r.readLine()).isEmpty();
    }

    @Test
    void rejectsLineOver512() throws Exception {
        CommandLineReader r = reader("A".repeat(600) + "\r\nNOOP\r\n");
        assertThatThrownBy(r::readLine).isInstanceOf(LineTooLongException.class);
        assertThat(r.readLine()).contains("NOOP");
    }

    @Test
    void exactly512IsAccepted() throws Exception {
        String line = "A".repeat(510);
        CommandLineReader r = reader(line + "\r\n");
        assertThat(r.readLine()).contains(line);
    }

    @Test
    void line513IsRejected() {
        CommandLineReader r = reader("A".repeat(511) + "\r\n");
        assertThatThrownBy(r::readLine).isInstanceOf(LineTooLongException.class);
    }

    @Test
    void eofInsideLineIsEof() throws Exception {
        assertThat(reader("NOOP").readLine()).isEmpty();
    }

    @Test
    void leavesFollowingBytesInStream() throws Exception {
        CommandLineReader r = reader("DATA\r\nbody");
        assertThat(r.readLine()).contains("DATA");
        assertThat(r.getStream().readAllBytes()).isEqualTo("body".getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void eofReturnsEmptyOnEmptyStream() throws IOException, LineTooLongException {
        assertThat(reader("").readLine()).isEmpty();
    }

    @Test
    void maxLineIsConfigurable() throws Exception {
        byte[] ok = ("A".repeat(253) + "\r\n").getBytes(StandardCharsets.US_ASCII); // 255 bytes with CRLF
        assertThat(new CommandLineReader(new ByteArrayInputStream(ok), 255).readLine())
                .contains("A".repeat(253));
        byte[] tooLong = ("A".repeat(254) + "\r\nNOOP\r\n").getBytes(StandardCharsets.US_ASCII); // 256 bytes
        CommandLineReader r = new CommandLineReader(new ByteArrayInputStream(tooLong), 255);
        assertThatThrownBy(r::readLine).isInstanceOf(LineTooLongException.class);
        assertThat(r.readLine()).contains("NOOP");
    }
}
