package kkachi.queue.bounce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;
import kkachi.common.MailAddress;
import kkachi.queue.Envelope;
import kkachi.queue.RecipientState;
import kkachi.queue.transport.Outcome;
import kkachi.queue.transport.RecipientResult;
import kkachi.store.BodyType;
import org.junit.jupiter.api.Test;

class DsnBuilderTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);
    private static final String ORIGINAL =
            "From: alice@a.test\r\nTo: carol@c.test\r\nSubject: hi\r\n\r\nSECRET BODY LINE\r\n";

    private final DsnBuilder builder = new DsnBuilder("mx.a.test", CLOCK);

    private static Envelope envelope(String sender) {
        MailAddress carol = new MailAddress("carol", "c.test");
        return new Envelope("Q123", sender, Instant.parse("2026-12-18T09:00:00Z"), 80, BodyType.SEVEN_BIT,
                3, Instant.parse("2026-12-18T10:00:00Z"), List.of(RecipientState.pending(carol)));
    }

    private static RecipientResult result(String local, String reply, String status, String mta) {
        return new RecipientResult(new MailAddress(local, "c.test"), Outcome.BOUNCED, "none", reply, status, mta);
    }

    private String build(List<RecipientResult> failed) {
        byte[] out = builder.build(envelope("alice@a.test"), ORIGINAL.getBytes(StandardCharsets.US_ASCII), failed);
        return new String(out, StandardCharsets.ISO_8859_1);
    }

    @Test
    void headersAndThreeParts() {
        String msg = build(List.of(result("carol", "550 5.1.1 <carol@c.test>: User unknown", "5.1.1", "mx.c.test")));
        assertThat(msg).contains("From: MAILER-DAEMON@mx.a.test\r\n")
                .contains("To: <alice@a.test>\r\n")
                .contains("Subject: Undelivered Mail Returned to Sender\r\n")
                .contains("Date: Fri, 18 Dec 2026 10:00:00 GMT\r\n")
                .contains("Auto-Submitted: auto-replied\r\n")
                .contains("MIME-Version: 1.0\r\n")
                .containsPattern("Message-ID: <" + CLOCK.millis() + "\\.[0-9a-f]+@mx\\.a\\.test>\r\n")
                .contains("Content-Type: multipart/report; report-type=delivery-status; boundary=\"")
                .endsWith("\r\n");
        var m = Pattern.compile("boundary=\"([^\"]+)\"").matcher(msg);
        assertThat(m.find()).isTrue();
        String boundary = m.group(1);
        assertThat(msg).endsWith("--" + boundary + "--\r\n");
        String[] parts = msg.split("--" + Pattern.quote(boundary) + "(--)?\r\n");
        // parts[0] is the header block, then three body parts
        assertThat(parts).hasSize(4);
        assertThat(parts[1]).contains("Content-Type: text/plain; charset=us-ascii");
        assertThat(parts[2]).contains("Content-Type: message/delivery-status");
        assertThat(parts[3]).contains("Content-Type: text/rfc822-headers");
        assertThat(parts[1]).contains("<carol@c.test>: 550 5.1.1 <carol@c.test>: User unknown");
        assertThat(parts[2]).contains("Reporting-MTA: dns; mx.a.test\r\n")
                .contains("Arrival-Date: Fri, 18 Dec 2026 09:00:00 GMT\r\n");
        assertThat(parts[3]).contains("From: alice@a.test\r\nTo: carol@c.test\r\nSubject: hi\r\n");
    }

    @Test
    void deliveryStatusFields() {
        String msg = build(List.of(
                result("carol", "550 5.1.1 <carol@c.test>: User unknown", "5.1.1", "mx.c.test"),
                result("dave", "Delivery time expired", "4.4.7", "")));
        int a = msg.indexOf("Final-Recipient: rfc822; carol@c.test");
        int b = msg.indexOf("Final-Recipient: rfc822; dave@c.test");
        assertThat(a).isPositive();
        assertThat(b).isGreaterThan(a);
        String first = msg.substring(a, b);
        String second = msg.substring(b);
        assertThat(first).contains("Action: failed\r\n").contains("Status: 5.1.1\r\n")
                .contains("Remote-MTA: dns; mx.c.test\r\n")
                .contains("Diagnostic-Code: smtp; 550 5.1.1 <carol@c.test>: User unknown\r\n")
                .endsWith("\r\n\r\n");
        assertThat(second).contains("Status: 4.4.7\r\n").doesNotContain("Remote-MTA").doesNotContain("Diagnostic-Code");
    }

    @Test
    void onlyOriginalHeadersIncluded() {
        assertThat(build(List.of(result("carol", "550 no", "5.0.0", "mx.c.test")))).doesNotContain("SECRET BODY LINE");
    }

    @Test
    void hostileReplyControlCharsAreStripped() {
        String msg = build(List.of(result("carol", "550 x\r\nBcc: evil@x.test", "5.0.0", "mx.c.test")));
        assertThat(msg).doesNotContain("\r\nBcc:").contains("Diagnostic-Code: smtp; 550 x  Bcc: evil@x.test\r\n");
    }

    @Test
    void boundaryAvoidsOriginalText() {
        String original = "Subject: =_kkachi_Q123_\r\n\r\n";
        byte[] out = builder.build(envelope("alice@a.test"), original.getBytes(StandardCharsets.US_ASCII),
                List.of(result("carol", "550 no", "5.0.0", "")));
        String msg = new String(out, StandardCharsets.ISO_8859_1);
        var m = Pattern.compile("boundary=\"([^\"]+)\"").matcher(msg);
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).startsWith("=_kkachi_Q123_");
    }

    @Test
    void nullSenderIsRejected() {
        assertThatThrownBy(() -> builder.build(envelope(""), ORIGINAL.getBytes(StandardCharsets.US_ASCII),
                List.of(result("carol", "550 no", "5.0.0", ""))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
