package kkachi.server;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import kkachi.common.PasswdFileUserDirectory;
import kkachi.pop3.Pop3Server;
import kkachi.smtp.RecipientPolicy;
import kkachi.smtp.SmtpConfig;
import kkachi.smtp.SmtpServer;
import kkachi.store.MaildirMailboxes;
import kkachi.store.MaildirStore;

/** The running mini mail server: wires config, user directory, store and SMTP listener. */
public final class Kkachi implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("kkachi");

    private final SmtpServer smtp;
    private final Pop3Server pop3;
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CountDownLatch closed = new CountDownLatch(1);

    private Kkachi(SmtpServer smtp, Pop3Server pop3) {
        this.smtp = smtp;
        this.pop3 = pop3;
    }

    /** Loads users, builds the pieces and starts listening. Throws ConfigException on bad users. */
    public static Kkachi start(KkachiConfig config) throws IOException {
        PasswdFileUserDirectory users = config.loadUsers();
        MaildirStore store = new MaildirStore(config.mailRoot(), config.myhostname());
        SmtpConfig smtpConfig = config.toSmtpConfig();
        RecipientPolicy policy = new RecipientPolicy(
                Set.copyOf(config.mydestination()), users, config.smtpdRecipientLimit(),
                java.util.List.of()); // TODO(Task 9): mynetworks setting
        SmtpServer smtp = new SmtpServer(smtpConfig, policy, store);
        smtp.start();
        // One loaded users file serves both RecipientPolicy and POP3 login.
        Pop3Server pop3 = new Pop3Server(config.toPop3Config(), users,
                new MaildirMailboxes(config.mailRoot(), config.maildirInfoSeparator()));
        try {
            pop3.start();
        } catch (IOException | RuntimeException e) {
            smtp.close();
            throw e;
        }
        LOG.info(() -> ": started host=" + config.myhostname()
                + " domains=" + config.mydestination()
                + " listen=" + config.inetInterfaces().getHostAddress() + ":" + smtp.port()
                + " pop3=" + config.inetInterfaces().getHostAddress() + ":" + pop3.port()
                + " mail_root=" + config.mailRoot()
                + " users=" + users.users().size());
        if (!config.inetInterfaces().isLoopbackAddress()) {
            LOG.warning(": inet_interfaces is not loopback: reachable from other machines;"
                    + " open-relay rules still apply (only mydestination recipients are accepted)");
        }
        return new Kkachi(smtp, pop3);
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

    /** Stops the POP3 and SMTP listeners and their sessions; safe to call more than once and from any thread. */
    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        try {
            try {
                pop3.close();
            } finally {
                smtp.close();
            }
            LOG.info(": stopped");
        } finally {
            closed.countDown();
        }
    }
}
