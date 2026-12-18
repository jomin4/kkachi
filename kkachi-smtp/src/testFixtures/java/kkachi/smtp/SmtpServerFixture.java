package kkachi.smtp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import kkachi.common.UserDirectory;
import kkachi.common.net.Cidr;
import kkachi.store.MailStore;
import kkachi.store.MaildirStore;

/** Starts an {@link SmtpServer} on a free loopback port for a test. */
public final class SmtpServerFixture implements AutoCloseable {

    private static final Set<String> USERS =
            Set.of("alice@kkachi.test", "bob@kkachi.test", "postmaster@kkachi.test");

    private final SmtpServer server;

    private SmtpServerFixture(SmtpServer server) {
        this.server = server;
    }

    public static SmtpConfig defaultConfig() {
        return new SmtpConfig(
                "mail.kkachi.test",
                InetAddress.getLoopbackAddress(),
                0,
                10240000,
                Duration.ofSeconds(5),
                "kkachi.test");
    }

    public static SmtpServerFixture start(Path mailRoot) {
        return start(mailRoot, defaultConfig());
    }

    public static SmtpServerFixture start(Path mailRoot, SmtpConfig config) {
        return start(config, new MaildirStore(mailRoot, config.hostname()));
    }

    public static SmtpServerFixture start(SmtpConfig config, MailStore store) {
        return start(config, store, List.of());
    }

    public static SmtpServerFixture start(SmtpConfig config, MailStore store, List<Cidr> mynetworks) {
        UserDirectory users = address -> USERS.contains(address.key());
        RecipientPolicy policy = new RecipientPolicy(Set.of(config.defaultDomain()), users, 100, mynetworks);
        SmtpServer server = new SmtpServer(config, policy, store);
        try {
            server.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new SmtpServerFixture(server);
    }

    public SmtpServer server() {
        return server;
    }

    public int port() {
        return server.port();
    }

    public SmtpTestClient connect() {
        return SmtpTestClient.connect(port());
    }

    @Override
    public void close() {
        server.close();
    }
}
