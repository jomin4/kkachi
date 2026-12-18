package kkachi.queue.transport;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import kkachi.common.MailAddress;
import kkachi.common.net.CommandLineReader;
import kkachi.common.net.MessageWriter;
import kkachi.queue.dns.MxHost;
import kkachi.queue.dns.MxResolver;
import kkachi.queue.dns.MxResult;
import kkachi.store.BodyType;

/** Delivers a message to the MX hosts of its domain over SMTP (RFC 5321 §3.3, §5.1). */
public final class SmtpTransport implements Transport {

    private static final Logger LOG = Logger.getLogger("smtp");
    private static final int MAX_REPLY_LINE = 2048;
    private static final String NONE = "none";

    private final String myhostname;
    private final MxResolver resolver;
    private final ClientTimeouts timeouts;

    public SmtpTransport(String myhostname, MxResolver resolver, ClientTimeouts timeouts) {
        this.myhostname = myhostname;
        this.resolver = resolver;
        this.timeouts = timeouts;
    }

    @Override
    public List<RecipientResult> deliver(DeliveryRequest request) throws InterruptedException {
        MxResult mx = resolver.resolve(request.domain());
        switch (mx) {
            case MxResult.NullMx n -> {
                // RFC 7505 §4.1: a Null MX domain accepts no mail; this is permanent.
                return all(request, Outcome.BOUNCED, NONE, "Domain does not accept mail (null MX)", "5.1.10", "");
            }
            case MxResult.NoSuchDomain n -> {
                return all(request, Outcome.BOUNCED, NONE, "Host or domain name not found", "5.1.2", "");
            }
            case MxResult.TempFailure t -> {
                return all(request, Outcome.DEFERRED, NONE, "DNS lookup failed: " + t.reason(), "4.4.3", "");
            }
            case MxResult.Hosts h -> {
                return deliverToHosts(request, h.hosts());
            }
        }
    }

    private List<RecipientResult> deliverToHosts(DeliveryRequest request, List<MxHost> hosts)
            throws InterruptedException {
        Attempt lastFailure = new Attempt.Failed(NONE, "no MX host to try", "4.4.1", "");
        for (MxHost host : hosts) {
            if (host.name().equalsIgnoreCase(myhostname)) {
                // RFC 5321 §5.1: delivering to ourselves would loop.
                return all(request, Outcome.BOUNCED, NONE,
                        "mail for " + request.domain() + " loops back to myself", "5.4.6", "");
            }
            Attempt attempt = tryHost(request, host);
            if (attempt instanceof Attempt.Done d) {
                return d.results();
            }
            lastFailure = attempt;
        }
        Attempt.Failed f = (Attempt.Failed) lastFailure;
        // RFC 5321 §4.5.4.1: a failure to reach any host is temporary; the queue retries.
        return all(request, Outcome.DEFERRED, f.relay(), f.reply(), f.status(), f.remoteMta());
    }

    private Attempt tryHost(DeliveryRequest request, MxHost host) throws InterruptedException {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host.name());
        } catch (UnknownHostException e) {
            return new Attempt.Failed(NONE, "connect to " + host.name() + ": " + e.getMessage(), "4.4.1", "");
        }
        Attempt last = new Attempt.Failed(NONE, "connect to " + host.name() + ": no address", "4.4.1", "");
        for (InetAddress address : addresses) {
            String relay = host.name() + "[" + address.getHostAddress() + "]:" + host.port();
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(address, host.port()), millis(timeouts.connect()));
            } catch (IOException e) {
                closeQuietly(socket);
                interruptCheck();
                last = new Attempt.Failed(NONE, "connect to " + relay + ": " + e.getMessage(), "4.4.1", "");
                continue;
            }
            Attempt attempt;
            try {
                attempt = new Session(socket, request, host, relay).run();
            } catch (IOException e) {
                // Opening the socket streams failed before any command was sent: try the next address.
                closeQuietly(socket);
                last = new Attempt.Failed(NONE, "connect to " + relay + ": " + e.getMessage(), "4.4.1", "");
                continue;
            }
            // Closed outside the try: a failing close() must not turn a finished conversation (whose
            // recipients may already be SENT) into a failure that would deliver again via the next host.
            closeQuietly(socket);
            return attempt;
        }
        return last;
    }

    private static void interruptCheck() throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException e) {
            // nothing more to do
        }
    }

    private static int millis(Duration d) {
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, d.toMillis()));
    }

    private static List<RecipientResult> all(
            DeliveryRequest request, Outcome outcome, String relay, String reply, String status, String remoteMta) {
        List<RecipientResult> out = new ArrayList<>();
        for (MailAddress r : request.recipients()) {
            out.add(new RecipientResult(r, outcome, relay, reply, status, remoteMta));
        }
        return out;
    }

    private static Outcome outcomeOf(SmtpReply reply) {
        // RFC 5321 §4.2.1: the first digit tells success (2), temporary failure (4) or permanent failure (5).
        return switch (reply.code() / 100) {
            case 2 -> Outcome.SENT;
            case 5 -> Outcome.BOUNCED;
            default -> Outcome.DEFERRED;
        };
    }

    private static boolean hasHighBit(byte[] data) {
        for (byte b : data) {
            if (b < 0) {
                return true;
            }
        }
        return false;
    }

    /** What one MX host gave: final results, or a failure that lets the next MX be tried. */
    private sealed interface Attempt {
        record Done(List<RecipientResult> results) implements Attempt {}

        record Failed(String relay, String reply, String status, String remoteMta) implements Attempt {}
    }

    /** One SMTP conversation. */
    private final class Session {
        private final Socket socket;
        private final DeliveryRequest request;
        private final MxHost host;
        private final String relay;
        private final CommandLineReader in;
        private final OutputStream out;
        private final RecipientResult[] results;
        private boolean eightBitMime;

        Session(Socket socket, DeliveryRequest request, MxHost host, String relay) throws IOException {
            this.socket = socket;
            this.request = request;
            this.host = host;
            this.relay = relay;
            this.in = new CommandLineReader(socket.getInputStream(), MAX_REPLY_LINE);
            this.out = new BufferedOutputStream(socket.getOutputStream());
            this.results = new RecipientResult[request.recipients().size()];
        }

        Attempt run() throws InterruptedException {
            boolean greeted = false;
            try {
                socket.setSoTimeout(millis(timeouts.greeting()));
                SmtpReply greeting = SmtpReply.read(in);
                log("<", greeting);
                if (greeting.code() != 220) {
                    // RFC 5321 §3.1: only 220 opens a session; try the next MX.
                    return new Attempt.Failed(NONE, greeting.firstLine(), "4.4.1", host.name());
                }
                greeted = true;
                socket.setSoTimeout(millis(timeouts.mailRcpt()));
                return converse();
            } catch (IOException e) {
                interruptCheck();
                if (!greeted) {
                    return new Attempt.Failed(NONE, "conversation with " + host.name() + ": " + e.getMessage(),
                            "4.4.1", "");
                }
                // RFC 5321 §4.5.3.2: a stalled or dropped peer is a temporary failure.
                String why = e instanceof java.net.SocketTimeoutException
                        ? "conversation with " + host.name() + " timed out"
                        : "lost connection with " + host.name() + ": " + e.getMessage();
                finish(Outcome.DEFERRED, why, "4.4.2");
                return new Attempt.Done(collect());
            }
        }

        private Attempt converse() throws IOException {
            // RFC 5321 §4.1.1.1: EHLO first; a 5xx means an old server, fall back to HELO.
            SmtpReply hello = command("EHLO " + myhostname);
            if (hello.code() / 100 == 5) {
                hello = command("HELO " + myhostname);
            } else if (hello.code() / 100 == 2) {
                for (String line : hello.lines().subList(1, hello.lines().size())) {
                    if (line.length() > 4 && line.substring(4).trim().equalsIgnoreCase("8BITMIME")) {
                        eightBitMime = true;
                    }
                }
            }
            if (hello.code() / 100 == 4) {
                quit();
                return failed(hello);
            }
            if (hello.code() / 100 != 2 && hello.code() / 100 != 5) {
                // RFC 5321 §4.2.1: EHLO/HELO answers are 2xx, 4xx or 5xx; anything else is a broken peer.
                quit();
                return new Attempt.Failed(NONE, "unexpected reply to EHLO/HELO: " + hello.firstLine(), "4.5.0",
                        host.name());
            }
            if (hello.code() / 100 == 5) {
                finishFrom(hello);
                quit();
                return new Attempt.Done(collect());
            }

            String mailFrom = "MAIL FROM:<" + request.sender() + ">";
            if (request.body() == BodyType.EIGHT_BIT_MIME) {
                if (eightBitMime) {
                    mailFrom += " BODY=8BITMIME"; // RFC 6152 §3
                } else if (hasHighBit(request.message())) {
                    // RFC 6152 §3: no 8-bit data to a server that did not announce 8BITMIME.
                    finish(Outcome.BOUNCED,
                            "message has 8-bit content but " + host.name() + " does not support 8BITMIME", "5.6.3");
                    quit();
                    return new Attempt.Done(collect());
                }
            }
            SmtpReply mail = command(mailFrom);
            if (mail.code() / 100 == 4) {
                quit();
                return failed(mail); // RFC 5321 §4.2.1: transient; the next MX may accept.
            }
            if (mail.code() / 100 != 2) {
                finishFrom(mail);
                quit();
                return new Attempt.Done(collect());
            }

            List<Integer> accepted = new ArrayList<>();
            for (int i = 0; i < results.length; i++) {
                MailAddress rcpt = request.recipients().get(i);
                SmtpReply reply = command("RCPT TO:<" + rcpt + ">");
                if (reply.code() / 100 == 2) {
                    accepted.add(i);
                } else {
                    results[i] = resultFor(i, reply);
                }
            }
            if (accepted.isEmpty()) {
                quit();
                return new Attempt.Done(collect());
            }

            socket.setSoTimeout(millis(timeouts.dataInit()));
            SmtpReply data = command("DATA");
            if (data.code() != 354) {
                if (data.code() / 100 == 4 || data.code() / 100 == 5) {
                    applyTo(accepted, data);
                } else {
                    // RFC 5321 §4.3.2: DATA is answered by 354, 4xx or 5xx; a 2xx would lose the message.
                    finish(Outcome.DEFERRED, "unexpected reply to DATA: " + data.firstLine(), "4.5.0");
                }
                quit();
                return new Attempt.Done(collect());
            }
            socket.setSoTimeout(millis(timeouts.dataBlock()));
            MessageWriter.write(new ByteArrayInputStream(request.message()), out); // RFC 5321 §4.5.2
            socket.setSoTimeout(millis(timeouts.dataEnd()));
            SmtpReply end = SmtpReply.read(in);
            log("<", end);
            applyTo(accepted, end);
            socket.setSoTimeout(millis(timeouts.mailRcpt()));
            quit();
            return new Attempt.Done(collect());
        }

        private void quit() {
            try {
                command("QUIT"); // RFC 5321 §4.1.1.10
            } catch (IOException e) {
                // results are already decided; a bad goodbye changes nothing
            }
        }

        private SmtpReply command(String line) throws IOException {
            LOG.log(Level.FINE, ": > {0}", line);
            out.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            SmtpReply reply = SmtpReply.read(in);
            log("<", reply);
            return reply;
        }

        private void log(String arrow, SmtpReply reply) {
            LOG.log(Level.FINE, ": {0} {1}", new Object[] {arrow, reply.firstLine()});
        }

        private RecipientResult resultFor(int i, SmtpReply reply) {
            return new RecipientResult(request.recipients().get(i), outcomeOf(reply), relay, reply.firstLine(),
                    reply.statusOrDefault(), host.name());
        }

        private void applyTo(List<Integer> indexes, SmtpReply reply) {
            for (int i : indexes) {
                results[i] = resultFor(i, reply);
            }
        }

        /** Applies one remote reply to everyone still undecided. */
        private void finishFrom(SmtpReply reply) {
            for (int i = 0; i < results.length; i++) {
                if (results[i] == null) {
                    results[i] = resultFor(i, reply);
                }
            }
        }

        /** Applies Kkachi's own verdict to everyone still undecided. */
        private void finish(Outcome outcome, String reply, String status) {
            for (int i = 0; i < results.length; i++) {
                if (results[i] == null) {
                    results[i] = new RecipientResult(request.recipients().get(i), outcome, relay, reply, status, "");
                }
            }
        }

        private List<RecipientResult> collect() {
            return List.of(results);
        }

        private Attempt.Failed failed(SmtpReply reply) {
            return new Attempt.Failed(relay, reply.firstLine(), reply.statusOrDefault(), host.name());
        }
    }
}
