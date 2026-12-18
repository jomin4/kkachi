package kkachi.server;

import java.io.IOException;
import java.time.Clock;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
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
import kkachi.store.MailStore;
import kkachi.store.MaildirMailboxes;
import kkachi.store.MaildirStore;

/** The running mini mail server: wires config, users, stores, the queue manager and the SMTP / POP3 listeners. */
public final class Kkachi implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("kkachi");
    private static final Logger QMGR = Logger.getLogger("qmgr");

    private final SmtpServer smtp;
    private final Pop3Server pop3;
    private final QueueManager qmgr;
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CountDownLatch closed = new CountDownLatch(1);

    private Kkachi(SmtpServer smtp, Pop3Server pop3, QueueManager qmgr) {
        this.smtp = smtp;
        this.pop3 = pop3;
        this.qmgr = qmgr;
    }

    /**
     * Loads users, builds the pieces and starts listening; outgoing mail finds its MX hosts in DNS.
     * Throws ConfigException on bad users.
     */
    public static Kkachi start(KkachiConfig config) throws IOException {
        return start(config, new JndiMxResolver(config.smtpClientPort()));
    }

    /** Same as {@link #start(KkachiConfig)} with another MX resolver (tests use a fake one, never real DNS). */
    static Kkachi start(KkachiConfig config, MxResolver resolver) throws IOException {
        PasswdFileUserDirectory users = config.loadUsers();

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
        // One loaded users file serves both RecipientPolicy and POP3 login.
        Pop3Server pop3 = new Pop3Server(config.toPop3Config(), users,
                new MaildirMailboxes(config.mailRoot(), config.maildirInfoSeparator()));
        // A listener that never started must not be closed (it has no socket yet).
        boolean smtpStarted = false;
        boolean pop3Started = false;
        try {
            smtp.start();
            smtpStarted = true;
            pop3.start();
            pop3Started = true;
            qmgr.start();
        } catch (IOException | RuntimeException e) {
            try {
                if (smtpStarted) {
                    smtp.close();
                }
                if (pop3Started) {
                    pop3.close();
                }
            } finally {
                qmgr.close();
            }
            throw e;
        }
        LOG.info(() -> ": started host=" + config.myhostname()
                + " domains=" + config.mydestination()
                + " listen=" + config.inetInterfaces().getHostAddress() + ":" + smtp.port()
                + " pop3=" + config.inetInterfaces().getHostAddress() + ":" + pop3.port()
                + " queue=" + config.queueDirectory()
                + " mynetworks=" + config.mynetworks().stream()
                        .map(c -> c.network().getHostAddress() + "/" + c.prefixLength()).toList()
                + " mail_root=" + config.mailRoot()
                + " users=" + users.users().size());
        if (!config.inetInterfaces().isLoopbackAddress()) {
            LOG.warning(": inet_interfaces is not loopback: reachable from other machines;"
                    + " open-relay rules still apply (other domains only from mynetworks)");
        }
        return new Kkachi(smtp, pop3, qmgr);
    }

    /** Stops SMTP first (no new mail), then POP3, then the queue manager; every step runs. */
    private static void closeAll(SmtpServer smtp, Pop3Server pop3, QueueManager qmgr) {
        try {
            smtp.close();
        } finally {
            try {
                pop3.close();
            } finally {
                qmgr.close();
            }
        }
    }

    public int pop3Port() {
        return pop3.port();
    }

    public int smtpPort() {
        return smtp.port();
    }

    /** Blocks until {@link #close()} is called. */
    public void awaitClose() throws InterruptedException {
        closed.await();
    }

    /**
     * Stops the SMTP and POP3 listeners and their sessions, then the queue manager (spec 8.6: running
     * deliveries stay queued for the next start); safe to call more than once and from any thread.
     */
    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        try {
            closeAll(smtp, pop3, qmgr);
            LOG.info(": stopped");
        } finally {
            closed.countDown();
        }
    }
}
