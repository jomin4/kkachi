package kkachi.queue.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import kkachi.common.AddressSyntaxException;
import kkachi.common.MailAddress;
import kkachi.queue.FakeMxResolver;
import kkachi.queue.ScriptedSmtpServer;
import kkachi.queue.dns.MxHost;
import kkachi.queue.dns.MxResolver;
import kkachi.queue.dns.MxResult;
import kkachi.store.BodyType;
import org.junit.jupiter.api.Test;

class SmtpTransportTest {

    private static final ClientTimeouts FAST = ClientTimeouts.uniform(Duration.ofSeconds(2));
    private static final String GREETING = "220 mx.b.test ESMTP";

    private static MailAddress addr(String s) {
        try {
            return MailAddress.parse(s);
        } catch (AddressSyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static DeliveryRequest request(BodyType body, byte[] message, String... rcpts) {
        return new DeliveryRequest(
                "Q1", "alice@a.test", "b.test", java.util.Arrays.stream(rcpts).map(SmtpTransportTest::addr).toList(),
                body, message);
    }

    private static DeliveryRequest request(String... rcpts) {
        return request(BodyType.SEVEN_BIT, "Subject: hi\r\n\r\nbody\r\n".getBytes(StandardCharsets.US_ASCII), rcpts);
    }

    private static SmtpTransport transport(MxResolver resolver) {
        return new SmtpTransport("mail.a.test", resolver, FAST);
    }

    private static SmtpTransport transportTo(ScriptedSmtpServer server) {
        return transport(new FakeMxResolver().route("b.test", server.port()));
    }

    /** Replier: simple 250 everywhere, with the given handlers overriding by line prefix. */
    private static Function<String, String> okExcept(Function<String, String> override) {
        return line -> {
            String o = override.apply(line);
            if (o != null) {
                return o;
            }
            if (line.startsWith("EHLO")) {
                return "250 mx.b.test";
            }
            if (line.equals("DATA")) {
                return "354 go ahead";
            }
            if (line.equals("QUIT")) {
                return "221 2.0.0 bye";
            }
            return "250 2.0.0 ok";
        };
    }

    private static final Function<String, String> NO_OVERRIDE = l -> null;

    @Test
    void deliversAndSendsExactBytes() throws Exception {
        byte[] msg = "Subject: hi\r\n\r\n.dotted\r\nbody\r\n".getBytes(StandardCharsets.US_ASCII);
        try (var server = ScriptedSmtpServer.start(GREETING, okExcept(NO_OVERRIDE))) {
            List<RecipientResult> results = transportTo(server)
                    .deliver(request(BodyType.SEVEN_BIT, msg, "bob@b.test", "carol@b.test"));

            assertThat(server.received())
                    .isEqualTo("EHLO mail.a.test\r\nMAIL FROM:<alice@a.test>\r\nRCPT TO:<bob@b.test>\r\n"
                            + "RCPT TO:<carol@b.test>\r\nDATA\r\n"
                            + "Subject: hi\r\n\r\n..dotted\r\nbody\r\n.\r\nQUIT\r\n");
            assertThat(results).extracting(RecipientResult::outcome).containsExactly(Outcome.SENT, Outcome.SENT);
            assertThat(results.get(0).relay()).isEqualTo("127.0.0.1[127.0.0.1]:" + server.port());
        }
    }

    @Test
    void perRecipientResults() throws Exception {
        var replier = okExcept(l -> {
            if (l.contains("carol")) {
                return "550 5.1.1 <carol@b.test>: User unknown";
            }
            if (l.contains("dan")) {
                return "451 4.2.1 busy";
            }
            return null;
        });
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test", "carol@b.test", "dan@b.test"));

            assertThat(r).extracting(RecipientResult::outcome)
                    .containsExactly(Outcome.SENT, Outcome.BOUNCED, Outcome.DEFERRED);
            assertThat(r.get(1).status()).isEqualTo("5.1.1");
            assertThat(r.get(1).remoteMta()).isEqualTo("127.0.0.1");
            assertThat(r.get(1).reply()).startsWith("550 5.1.1");
            assertThat(r.get(2).status()).isEqualTo("4.2.1");
        }
    }

    @Test
    void multilineAndPlainReplies() throws Exception {
        var replier = okExcept(l -> {
            if (l.startsWith("EHLO")) {
                return "250-mx.b.test\r\n250-PIPELINING\r\n250 SIZE 1000";
            }
            if (l.contains("carol")) {
                return "550 no such user";
            }
            return null;
        });
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test", "carol@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.SENT);
            assertThat(r.get(1).outcome()).isEqualTo(Outcome.BOUNCED);
            assertThat(r.get(1).status()).isEqualTo("5.0.0");
        }
    }

    @Test
    void dataRejectedAppliesToAccepted() throws Exception {
        var replier = okExcept(l -> l.equals("<END-OF-DATA>") ? "554 5.6.0 rejected" : null);
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test", "carol@b.test"));

            assertThat(r).extracting(RecipientResult::outcome).containsExactly(Outcome.BOUNCED, Outcome.BOUNCED);
            assertThat(r.get(0).status()).isEqualTo("5.6.0");
        }
    }

    @Test
    void noAcceptedRecipientSkipsData() throws Exception {
        var replier = okExcept(l -> l.startsWith("RCPT") ? "550 5.1.1 nope" : null);
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test", "carol@b.test"));

            assertThat(r).extracting(RecipientResult::outcome).containsExactly(Outcome.BOUNCED, Outcome.BOUNCED);
            assertThat(server.received()).doesNotContain("DATA").endsWith("QUIT\r\n");
        }
    }

    @Test
    void ehloRejectedFallsBackToHelo() throws Exception {
        var replier = okExcept(l -> {
            if (l.startsWith("EHLO")) {
                return "502 5.5.1 not implemented";
            }
            if (l.startsWith("HELO")) {
                return "250 mx.b.test";
            }
            return null;
        });
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.SENT);
            assertThat(server.received()).startsWith("EHLO mail.a.test\r\nHELO mail.a.test\r\nMAIL FROM:");
        }
    }

    @Test
    void badGreetingTriesNextMx() throws Exception {
        try (var bad = ScriptedSmtpServer.start("554 go away", okExcept(NO_OVERRIDE));
                var good = ScriptedSmtpServer.start(GREETING, okExcept(NO_OVERRIDE))) {
            MxResolver two = d -> new MxResult.Hosts(
                    List.of(new MxHost("127.0.0.1", bad.port()), new MxHost("127.0.0.1", good.port())));
            List<RecipientResult> r = transport(two).deliver(request("bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.SENT);
            assertThat(bad.received()).doesNotContain("MAIL");
            assertThat(good.received()).contains("MAIL FROM:");
        }
    }

    @Test
    void connectionRefusedDefers() throws Exception {
        int closedPort;
        try (ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            closedPort = s.getLocalPort();
        }
        List<RecipientResult> r = transport(new FakeMxResolver().route("b.test", closedPort))
                .deliver(request("bob@b.test"));

        assertThat(r.get(0).outcome()).isEqualTo(Outcome.DEFERRED);
        assertThat(r.get(0).status()).isEqualTo("4.4.1");
        assertThat(r.get(0).relay()).isEqualTo("none");
        assertThat(r.get(0).reply()).startsWith("connect to 127.0.0.1[127.0.0.1]:" + closedPort);
    }

    @Test
    void silentServerTimesOut() throws Exception {
        try (var server = ScriptedSmtpServer.start(null, okExcept(NO_OVERRIDE))) {
            var t = new SmtpTransport("mail.a.test", new FakeMxResolver().route("b.test", server.port()),
                    ClientTimeouts.uniform(Duration.ofMillis(200)));
            List<RecipientResult> r = t.deliver(request("bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.DEFERRED);
        }
    }

    @Test
    void dropAfterRcptDefersUndecided() throws Exception {
        var replier = okExcept(NO_OVERRIDE);
        Function<String, String> dropOnData = l -> l.equals("DATA") ? null : replier.apply(l);
        try (var server = ScriptedSmtpServer.start(GREETING, dropOnData)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test", "carol@b.test"));

            assertThat(r).extracting(RecipientResult::outcome).containsExactly(Outcome.DEFERRED, Outcome.DEFERRED);
            assertThat(r.get(0).status()).isEqualTo("4.4.2");
        }
    }

    @Test
    void eightBitToNon8bitmimeServerBounces() throws Exception {
        byte[] msg = "Subject: x\r\n\r\n한글\r\n".getBytes(StandardCharsets.UTF_8);
        try (var server = ScriptedSmtpServer.start(GREETING, okExcept(NO_OVERRIDE))) {
            List<RecipientResult> r = transportTo(server).deliver(request(BodyType.EIGHT_BIT_MIME, msg, "bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.BOUNCED);
            assertThat(r.get(0).status()).isEqualTo("5.6.3");
            assertThat(server.received()).doesNotContain("MAIL").endsWith("QUIT\r\n");
        }
    }

    @Test
    void eightBitWithAdvertisementSendsBodyParam() throws Exception {
        var replier = okExcept(l -> l.startsWith("EHLO") ? "250-mx.b.test\r\n250 8BITMIME" : null);
        byte[] msg = "Subject: x\r\n\r\n한글\r\n".getBytes(StandardCharsets.UTF_8);
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request(BodyType.EIGHT_BIT_MIME, msg, "bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.SENT);
            assertThat(server.received()).contains("MAIL FROM:<alice@a.test> BODY=8BITMIME\r\n");
        }
    }

    @Test
    void mxPointingToSelfBounces() throws Exception {
        MxResolver self = d -> new MxResult.Hosts(List.of(new MxHost("MAIL.a.test", 1)));
        List<RecipientResult> r = transport(self).deliver(request("bob@b.test"));

        assertThat(r.get(0).outcome()).isEqualTo(Outcome.BOUNCED);
        assertThat(r.get(0).status()).isEqualTo("5.4.6");
        assertThat(r.get(0).reply()).isEqualTo("mail for b.test loops back to myself");
    }

    @Test
    void nullMxAndNxdomainBounce() throws Exception {
        var resolver = new FakeMxResolver().nullMx("b.test").noSuchDomain("c.test");
        List<RecipientResult> a = transport(resolver).deliver(request("bob@b.test"));
        assertThat(a.get(0).outcome()).isEqualTo(Outcome.BOUNCED);
        assertThat(a.get(0).status()).isEqualTo("5.1.10");
        assertThat(a.get(0).relay()).isEqualTo("none");

        List<RecipientResult> b = transport(resolver).deliver(new DeliveryRequest("Q2", "alice@a.test", "c.test", List.of(addr("bob@c.test")),
                BodyType.SEVEN_BIT, new byte[0]));
        assertThat(b.get(0).status()).isEqualTo("5.1.2");
    }

    @Test
    void dnsTempFailureDefers() throws Exception {
        List<RecipientResult> r = transport(new FakeMxResolver().tempFailure("b.test")).deliver(request("bob@b.test"));

        assertThat(r.get(0).outcome()).isEqualTo(Outcome.DEFERRED);
        assertThat(r.get(0).status()).isEqualTo("4.4.3");
    }

    @Test
    void dataAnswered250IsNotSent() throws Exception {
        var replier = okExcept(l -> l.equals("DATA") ? "250 2.0.0 ok" : null);
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.DEFERRED);
            assertThat(r.get(0).status()).isEqualTo("4.5.0");
            assertThat(server.received()).doesNotContain("body").endsWith("QUIT\r\n");
        }
    }

    @Test
    void ehloAnswered354IsProtocolError() throws Exception {
        var replier = okExcept(l -> l.startsWith("EHLO") ? "354 what" : null);
        try (var server = ScriptedSmtpServer.start(GREETING, replier)) {
            List<RecipientResult> r = transportTo(server).deliver(request("bob@b.test"));

            assertThat(r.get(0).outcome()).isEqualTo(Outcome.DEFERRED);
            assertThat(r.get(0).status()).isEqualTo("4.5.0");
            assertThat(server.received()).doesNotContain("MAIL");
        }
    }
}
