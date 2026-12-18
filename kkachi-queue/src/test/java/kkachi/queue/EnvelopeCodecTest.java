package kkachi.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.queue.RecipientState.Status;
import kkachi.store.BodyType;
import org.junit.jupiter.api.Test;

class EnvelopeCodecTest {
    private static final String EXAMPLE = "version=1\n"
            + "id=6B24E9A90000\n"
            + "sender=alice@kkachi.test\n"
            + "arrival=2026-12-18T01:02:03Z\n"
            + "size=472\n"
            + "body=8BITMIME\n"
            + "attempts=1\n"
            + "next=2026-12-18T01:07:03Z\n"
            + "rcpt=deferred 1 carol@c.test mx.c.test[127.0.0.1]:25 451 4.3.0 try later\n"
            + "rcpt=pending 0 bob@b.test - \n";

    private static MailAddress addr(String s) throws AddressSyntaxException {
        return MailAddress.parse(s);
    }

    private static Envelope example() throws AddressSyntaxException {
        return new Envelope("6B24E9A90000", "alice@kkachi.test", Instant.parse("2026-12-18T01:02:03Z"), 472,
                BodyType.EIGHT_BIT_MIME, 1, Instant.parse("2026-12-18T01:07:03Z"),
                List.of(new RecipientState(addr("carol@c.test"), Status.DEFERRED, 1,
                                "mx.c.test[127.0.0.1]:25", "451 4.3.0 try later"),
                        new RecipientState(addr("bob@b.test"), Status.PENDING, 0, "-", "")));
    }

    @Test
    void exactBytes() throws Exception {
        assertThat(new String(EnvelopeCodec.write(example()), StandardCharsets.UTF_8)).isEqualTo(EXAMPLE);
        assertThat(EnvelopeCodec.read(EXAMPLE.getBytes(StandardCharsets.UTF_8))).isEqualTo(example());
    }

    @Test
    void roundTrip() throws Exception {
        Envelope e = new Envelope("ABC", "", Instant.parse("2026-01-01T00:00:00Z"), 0, BodyType.SEVEN_BIT, 3,
                Instant.parse("2026-01-01T00:10:00Z"),
                List.of(new RecipientState(addr("a@x.test"), Status.SENT, 2, "mx.x.test[127.0.0.1]:25", "250 2.0.0 ok  fine"),
                        new RecipientState(addr("b@x.test"), Status.BOUNCED, 1, "mx.x.test[127.0.0.1]:25", "550 5.1.1 no"),
                        new RecipientState(addr("c@x.test"), Status.PENDING, 0, "-", "")));
        byte[] bytes = EnvelopeCodec.write(e);
        assertThat(new String(bytes, StandardCharsets.UTF_8)).contains("sender=\n");
        assertThat(EnvelopeCodec.read(bytes)).isEqualTo(e);
    }

    @Test
    void controlCharsInReplyAreBlanked() throws Exception {
        Envelope e = new Envelope("ABC", "", Instant.parse("2026-01-01T00:00:00Z"), 0, BodyType.SEVEN_BIT, 1,
                Instant.parse("2026-01-01T00:10:00Z"),
                List.of(new RecipientState(addr("a@x.test"), Status.DEFERRED, 1, "-", "451 a\r\nrcpt=sent 9\u007fz\u0000")));
        String text = new String(EnvelopeCodec.write(e), StandardCharsets.UTF_8);
        assertThat(text).contains("rcpt=deferred 1 a@x.test - 451 a  rcpt=sent 9 z \n");
        assertThat(EnvelopeCodec.read(text.getBytes(StandardCharsets.UTF_8)).recipients()).hasSize(1);
    }

    @Test
    void unfinishedIsPendingAndDeferred() throws Exception {
        Envelope e = example();
        assertThat(e.unfinished()).hasSize(2);
        Envelope done = e.with(List.of(new RecipientState(addr("a@x.test"), Status.SENT, 1, "-", "")), 2,
                Instant.parse("2026-12-19T00:00:00Z"));
        assertThat(done.unfinished()).isEmpty();
        assertThat(done.attempts()).isEqualTo(2);
    }

    @Test
    void rejectsUnknownVersion() {
        assertThatThrownBy(() -> EnvelopeCodec.read(EXAMPLE.replace("version=1", "version=2").getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(EnvelopeFormatException.class);
    }

    @Test
    void rejectsMissingKey() {
        assertThatThrownBy(() -> EnvelopeCodec.read(EXAMPLE.replace("size=472\n", "").getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(EnvelopeFormatException.class);
    }

    @Test
    void rejectsBadStatus() {
        assertThatThrownBy(() -> EnvelopeCodec.read(EXAMPLE.replace("rcpt=pending", "rcpt=bogus").getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(EnvelopeFormatException.class);
    }
}
