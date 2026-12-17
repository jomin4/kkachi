package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DataReaderTest {

    private static InputStream stream(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.US_ASCII));
    }

    private static DataResult read(String s) throws IOException {
        return DataReader.read(stream(s), 1000);
    }

    private static String text(DataResult r) {
        return new String(r.content(), StandardCharsets.US_ASCII);
    }

    @Test
    void readsUntilDotLine() throws IOException {
        DataResult r = read("a\r\nb\r\n.\r\n");
        assertThat(text(r)).isEqualTo("a\r\nb\r\n");
        assertThat(r.size()).isEqualTo(6);
        assertThat(r.tooLarge()).isFalse();
        assertThat(r.bareCrOrLf()).isFalse();
    }

    @Test
    void emptyMessage() throws IOException {
        DataResult r = read(".\r\n");
        assertThat(r.content()).isEmpty();
        assertThat(r.size()).isZero();
    }

    @Test
    void unstuffsLeadingDot() throws IOException {
        DataResult r = read("..x\r\n.\r\n");
        assertThat(text(r)).isEqualTo(".x\r\n");
        assertThat(r.size()).isEqualTo(4);
    }

    @Test
    void lfDotLfIsNotEnd() throws IOException {
        DataResult r = read("a\n.\nb\r\n.\r\n");
        assertThat(r.bareCrOrLf()).isTrue();
        assertThat(text(r)).isEqualTo("a\n.\nb\r\n");
    }

    @Test
    void detectsBareCr() throws IOException {
        DataResult r = read("a\rb\r\n.\r\n");
        assertThat(r.bareCrOrLf()).isTrue();
        assertThat(text(r)).isEqualTo("a\rb\r\n");
    }

    @Test
    void bareCrBeforeDotDoesNotStartLine() throws IOException {
        DataResult r = read("a\r.\r\n.\r\n");
        assertThat(r.bareCrOrLf()).isTrue();
        assertThat(text(r)).isEqualTo("a\r.\r\n");
    }

    @Test
    void dotFollowedByTextIsUnstuffedOnly() throws IOException {
        DataResult r = read(".\rx\r\n.\r\n");
        assertThat(r.bareCrOrLf()).isTrue();
        assertThat(text(r)).isEqualTo("\rx\r\n");
    }

    @Test
    void tooLargeStillConsumesToEnd() throws IOException {
        InputStream in = stream("0123456789\r\n.\r\nNOOP\r\n");
        DataResult r = DataReader.read(in, 5);
        assertThat(r.tooLarge()).isTrue();
        assertThat(r.size()).isEqualTo(12);
        assertThat(new String(in.readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("NOOP\r\n");
    }

    @Test
    void exactlyLimitIsNotTooLarge() throws IOException {
        DataResult r = DataReader.read(stream("abc\r\n.\r\n"), 5);
        assertThat(r.tooLarge()).isFalse();
    }

    @Test
    void eofBeforeEndThrows() {
        assertThatThrownBy(() -> read("abc\r\n")).isInstanceOf(EOFException.class);
    }

    @Test
    void leavesFollowingBytesUnread() throws IOException {
        InputStream in = stream(".\r\nQUIT\r\n");
        DataReader.read(in, 1000);
        assertThat(new String(in.readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("QUIT\r\n");
    }

    /** Fake end markers (smuggling vectors) must not end the body early. */
    private static void assertNotEndedEarly(String data, String expectedBody) throws IOException {
        InputStream in = stream(data + "NOOP\r\n");
        DataResult r = DataReader.read(in, 1000);
        assertThat(text(r)).isEqualTo(expectedBody);
        assertThat(r.bareCrOrLf()).isTrue();
        assertThat(new String(in.readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("NOOP\r\n");
    }

    @Test
    void lfDotCrlfIsNotEnd() throws IOException {
        assertNotEndedEarly("a\n.\r\nMAIL FROM:<x@other.test>\r\n.\r\n",
                "a\n.\r\nMAIL FROM:<x@other.test>\r\n");
    }

    @Test
    void crlfDotLfIsNotEnd() throws IOException {
        // the dot starts a CRLF line, so it is taken as stuffing; the LF after it is bare
        assertNotEndedEarly("a\r\n.\nMAIL FROM:<x@other.test>\r\n.\r\n",
                "a\r\n\nMAIL FROM:<x@other.test>\r\n");
    }

    @Test
    void crDotCrlfIsNotEnd() throws IOException {
        assertNotEndedEarly("a\r.\r\nMAIL FROM:<x@other.test>\r\n.\r\n",
                "a\r.\r\nMAIL FROM:<x@other.test>\r\n");
    }
}
