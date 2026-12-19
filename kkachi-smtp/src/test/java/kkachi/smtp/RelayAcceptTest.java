package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kkachi.common.net.Cidr;
import kkachi.store.BodyType;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import org.junit.jupiter.api.Test;

/** A trusted client relays to foreign domains; the Delivery carries queue data (RFC 5321 §3.9.2, RFC 6152). */
class RelayAcceptTest {

    @Test
    void trustedClientRelaysAndDeliveryCarriesQueueData() {
        List<Delivery> seen = new CopyOnWriteArrayList<>();
        MailStore recording = d -> {
            seen.add(d);
            return List.of();
        };
        try (SmtpServerFixture f = SmtpServerFixture.start(
                SmtpServerFixture.defaultConfig(), recording, List.of(Cidr.parse("127.0.0.1/32")));
                SmtpTestClient c = f.connect()) {
            c.readReply();
            c.send("EHLO c.test\r\n");
            c.readReply();
            c.send("MAIL FROM:<alice@kkachi.test> BODY=8BITMIME\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<bob@b.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("RCPT TO:<carol@c.test>\r\n");
            assertThat(c.readReply()).startsWith("250 ");
            c.send("DATA\r\n");
            assertThat(c.readReply()).startsWith("354 ");
            c.send("Subject: hi\r\n\r\nbody\r\n.\r\n");
            String done = c.readReply();
            Matcher m = Pattern.compile("^250 2\\.0\\.0 Ok: queued as (\\S+)").matcher(done);
            assertThat(m.find()).as(done).isTrue();

            assertThat(seen).hasSize(1);
            Delivery d = seen.getFirst();
            assertThat(d.queueId()).isEqualTo(m.group(1));
            assertThat(d.bodyType()).isEqualTo(BodyType.EIGHT_BIT_MIME);
            String shared = new String(d.sharedTraceHeaders(), StandardCharsets.US_ASCII);
            assertThat(shared).startsWith("Received: from ").doesNotContain("for <").endsWith("\r\n");
        }
    }
}
