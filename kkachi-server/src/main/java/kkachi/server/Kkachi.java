package kkachi.server;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import javax.net.ssl.SSLContext;
import kkachi.common.PasswdFileUserDirectory;
import kkachi.pop3.Pop3Server;
import kkachi.queue.QueueManager;
import kkachi.queue.QueueStore;
import kkachi.queue.RecoveryReport;
import kkachi.queue.dns.JndiMxResolver;
import kkachi.queue.dns.MxResolver;
import kkachi.queue.transport.ClientTimeouts;
import kkachi.queue.transport.SmtpTransport;
import kkachi.smtp.RecipientPolicy;
import kkachi.smtp.SmtpServer;
import kkachi.smtp.SubmissionConfig;
import kkachi.store.MailStore;
import kkachi.store.MaildirMailboxes;
import kkachi.store.MaildirStore;

/**
 * The running mini mail server: wires config, users, stores, the queue manager and the listeners: the
 * receiving SMTP port, the submission port (when a keystore is set, spec 6.2) and POP3.
 */
public final class Kkachi implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("kkachi");
    private static final Logger QMGR = Logger.getLogger("qmgr");

    private final SmtpServer smtp;
    /** Null when the submission port is off (no smtpd_tls_keystore, spec 6.2). */
    private final SmtpServer submission;
    private final Pop3Server pop3;
    private final QueueManager qmgr;
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CountDownLatch closed = new CountDownLatch(1);

    private Kkachi(SmtpServer smtp, SmtpServer submission, Pop3Server pop3, QueueManager qmgr) {
        this.smtp = smtp;
        this.submission = submission;
        this.pop3 = pop3;
        this.qmgr = qmgr;
    }

    /**
     * Loads users, builds the pieces and starts listening; outgoing mail finds its MX hosts in DNS.
     * Throws ConfigException on bad users or an unusable keystore.
     */
    public static Kkachi start(KkachiConfig config) throws IOException {
        return start(config, new JndiMxResolver(config.smtpClientPort()));
    }

    /** Same as {@link #start(KkachiConfig)} with another MX resolver (tests use a fake one, never real DNS). */
    static Kkachi start(KkachiConfig config, MxResolver resolver) throws IOException {
        PasswdFileUserDirectory users = config.loadUsers();
        // Read the keystore before anything starts: a bad one is a start error (spec 6.2).
        SSLContext tls = config.smtpdTlsKeystore()
                .map(file -> TlsContexts.load(file, config.smtpdTlsKeystorePassword()))
                .orElse(null);

        // Spec 8.6: clean up the queue before SMTP accepts anything.
        QueueStore queue = new QueueStore(config.queueDirectory());
        RecoveryReport report = queue.recover();
        QMGR.info(() -> ": recovered=" + report.recovered() + " tmp_removed=" + report.tmpRemoved()
                + " orphans_removed=" + report.orphanBodiesRemoved());

        Clock clock = Clock.systemUTC();
        MaildirStore maildir = new MaildirStore(config.mailRoot(), config.myhostname());
        // Bounces take the same way as received mail (spec 9.3); the router is built just below.
        AtomicReference<MailStore> router = new AtomicReference<>();
        QueueManager qmgr = new QueueManager(config.toQueueConfig(), queue,
                new SmtpTransport(config.myhostname(), resolver, ClientTimeouts.rfc5321()),
                delivery -> router.get().deliver(delivery), clock);
        Set<String> domains = Set.copyOf(config.mydestination());
        router.set(new RoutingStore(domains, users, maildir, queue, qmgr::wakeUp, clock));

        RecipientPolicy policy = new RecipientPolicy(domains, users, config.smtpdRecipientLimit(),
                config.mynetworks());
        SmtpServer smtp = new SmtpServer(config.toSmtpConfig(), policy, router.get());
        // Spec 9: the submission port shares the router, the users and the policy rules; it differs only in
        // STARTTLS + AUTH (RFC 6409, RFC 4954). One second per failed AUTH (spec 7.4, like Postfix).
        SmtpServer submission = null;
        if (tls != null) {
            submission = new SmtpServer(config.toSubmissionSmtpConfig(), policy, router.get(),
                    new SubmissionConfig(tls, users, Duration.ofSeconds(1)));
        } else {
            LOG.info(": submission disabled: smtpd_tls_keystore is not set");
        }
        // One loaded users file serves both RecipientPolicy and POP3 login.
        Pop3Server pop3 = new Pop3Server(config.toPop3Config(), users,
                new MaildirMailboxes(config.mailRoot(), config.maildirInfoSeparator()));
        // A listener that never started must not be closed (it has no socket yet).
        boolean smtpStarted = false;
        boolean submissionStarted = false;
        boolean pop3Started = false;
        try {
            smtp.start();
            smtpStarted = true;
            if (submission != null) {
                submission.start();
                submissionStarted = true;
            }
            pop3.start();
            pop3Started = true;
            qmgr.start();
        } catch (IOException | RuntimeException e) {
            try {
                if (smtpStarted) {
                    smtp.close();
                }
                if (submissionStarted) {
                    submission.close();
                }
                if (pop3Started) {
                    pop3.close();
                }
            } finally {
                qmgr.close();
            }
            throw e;
        }
        String submissionAt = submission == null ? "off"
                : config.inetInterfaces().getHostAddress() + ":" + submission.port();
        LOG.info(() -> ": started host=" + config.myhostname()
                + " domains=" + config.mydestination()
                + " listen=" + config.inetInterfaces().getHostAddress() + ":" + smtp.port()
                + " submission=" + submissionAt
                + " pop3=" + config.inetInterfaces().getHostAddress() + ":" + pop3.port()
                + " queue=" + config.queueDirectory()
                + " mynetworks=" + config.mynetworks().stream()
                        .map(c -> c.network().getHostAddress() + "/" + c.prefixLength()).toList()
                + " mail_root=" + config.mailRoot()
                + " users=" + users.users().size());
        if (!config.inetInterfaces().isLoopbackAddress()) {
            LOG.warning(": inet_interfaces is not loopback: reachable from other machines;"
                    + " open-relay rules still apply (other domains only from mynetworks"
                    + " or after AUTH on the submission port)");
        }
        return new Kkachi(smtp, submission, pop3, qmgr);
    }

    /**
     * Stops the receiving port first, then submission (no new mail), then POP3, then the queue manager;
     * every step runs.
     */
    private static void closeAll(SmtpServer smtp, SmtpServer submission, Pop3Server pop3, QueueManager qmgr) {
        try {
            smtp.close();
        } finally {
            try {
                if (submission != null) {
                    submission.close();
                }
            } finally {
                try {
                    pop3.close();
                } finally {
                    qmgr.close();
                }
            }
        }
    }

    public int pop3Port() {
        return pop3.port();
    }

    public int smtpPort() {
        return smtp.port();
    }

    /** The bound submission port, or empty when it is off (spec 6.2). */
    public OptionalInt submissionPort() {
        return submission == null ? OptionalInt.empty() : OptionalInt.of(submission.port());
    }

    /** Blocks until {@link #close()} is called. */
    public void awaitClose() throws InterruptedException {
        closed.await();
    }

    /**
     * Stops the SMTP (receiving, submission) and POP3 listeners and their sessions, then the queue manager (spec 8.6: running
     * deliveries stay queued for the next start); safe to call more than once and from any thread.
     */
    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        try {
            closeAll(smtp, submission, pop3, qmgr);
            LOG.info(": stopped");
        } finally {
            closed.countDown();
        }
    }
}
