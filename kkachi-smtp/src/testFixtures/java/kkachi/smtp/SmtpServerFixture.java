package kkachi.smtp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kkachi.common.AddressSyntaxException;
import kkachi.common.Authenticator;
import kkachi.common.MailAddress;
import kkachi.common.UserDirectory;
import kkachi.common.net.Cidr;
import kkachi.store.MailStore;
import kkachi.store.MaildirStore;

/** Starts an {@link SmtpServer} on a free loopback port for a test. */
public final class SmtpServerFixture implements AutoCloseable {

    private static final Set<String> USERS =
            Set.of("alice@kkachi.test", "bob@kkachi.test", "postmaster@kkachi.test");

    /** Login passwords of the test users, by {@link MailAddress#key()}. */
    private static final Map<String, String> PASSWORDS = Map.of(
            "alice@kkachi.test", "alice-pw",
            "bob@kkachi.test", "bob-pw",
            "hangul@kkachi.test", "비밀번호"); // non-ASCII password (RFC 4616 §2: UTF-8)

    /** Accepts the test users above; the login is matched case-insensitively by address key. */
    public static final Authenticator TEST_AUTHENTICATOR = (login, password) -> {
        MailAddress address;
        try {
            address = MailAddress.parse(login);
        } catch (AddressSyntaxException e) {
            return Optional.empty();
        }
        String expected = PASSWORDS.get(address.key());
        if (expected == null || !Arrays.equals(expected.toCharArray(), password)) {
            return Optional.empty();
        }
        return Optional.of(address);
    };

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

    /** Submission settings for tests: the test keystore, the test users, a short AUTH delay. */
    public static SubmissionConfig testSubmission() {
        return new SubmissionConfig(TestTls.serverContext(), TEST_AUTHENTICATOR, Duration.ofMillis(10));
    }

    /** A submission port (spec section 7.1) on a free loopback port. */
    public static SmtpServerFixture startSubmission(Path mailRoot) {
        SmtpConfig config = defaultConfig();
        return startSubmission(config, new MaildirStore(mailRoot, config.hostname()), testSubmission());
    }

    public static SmtpServerFixture startSubmission(SmtpConfig config, MailStore store,
            SubmissionConfig submission) {
        return startSubmission(config, store, submission, List.of());
    }

    /** A submission port whose policy also has {@code mynetworks} (it must not bypass AUTH, spec 7.5). */
    public static SmtpServerFixture startSubmission(SmtpConfig config, MailStore store,
            SubmissionConfig submission, List<Cidr> mynetworks) {
        return launch(new SmtpServer(config, policy(config, mynetworks), store, submission));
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
        return launch(new SmtpServer(config, policy(config, mynetworks), store));
    }

    private static RecipientPolicy policy(SmtpConfig config, List<Cidr> mynetworks) {
        UserDirectory users = address -> USERS.contains(address.key());
        return new RecipientPolicy(Set.of(config.defaultDomain()), users, 100, mynetworks);
    }

    private static SmtpServerFixture launch(SmtpServer server) {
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
