package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import kkachi.common.PasswordHash;
import kkachi.smtp.SmtpTestClient;

/** Helpers for tests that run whole Kkachi servers for {@code a.test} and {@code b.test} in one JVM. */
final class RelayFixture {

    static final String PASSWORD = "secret";

    private RelayFixture() {}

    private static String slashes(Path p) {
        return p.toString().replace('\\', '/');
    }

    /**
     * Writes kkachi.conf and a users file for {@code domain} under {@code dir} (ports 0, everything in
     * {@code dir}) and loads it. Every user has the password {@link #PASSWORD}.
     */
    static KkachiConfig config(Path dir, String domain, List<String> users, String extra) throws IOException {
        Files.createDirectories(dir);
        String hash = PasswordHash.create(PASSWORD.toCharArray());
        StringBuilder u = new StringBuilder();
        for (String user : users) {
            u.append(user).append('@').append(domain).append(':').append(hash).append('\n');
        }
        u.append("postmaster@").append(domain).append(":\n");
        Files.writeString(dir.resolve("users"), u, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("kkachi.conf"), String.join("\n",
                "myhostname = mail." + domain,
                "mydestination = " + domain,
                "smtpd_port = 0",
                "pop3_port = 0",
                "mail_root = " + slashes(dir.resolve("maildir")),
                "users_file = " + slashes(dir.resolve("users")),
                "queue_directory = " + slashes(dir.resolve("queue")),
                "submission_port = 0",
                extra), StandardCharsets.UTF_8);
        return KkachiConfig.load(dir.resolve("kkachi.conf"));
    }

    /**
     * The file loader refuses queue times below one second (spec 6.2); the record itself does not, so
     * tests copy a loaded config with millisecond retry and scan times.
     */
    static KkachiConfig fastQueue(KkachiConfig c) {
        return new KkachiConfig(c.myhostname(), c.mydestination(), c.inetInterfaces(), c.smtpdPort(),
                c.messageSizeLimit(), c.smtpdRecipientLimit(), c.smtpdTimeout(), c.mailRoot(), c.usersFile(),
                c.logFile(), c.pop3Port(), c.pop3Timeout(), c.maildirInfoSeparator(), c.mynetworks(),
                c.queueDirectory(), Duration.ofMillis(100), Duration.ofMillis(300), Duration.ofMinutes(1),
                Duration.ofMillis(200), c.smtpClientPort(), c.defaultProcessLimit(), c.hopcountLimit(),
                c.submissionPort(), c.smtpdTlsKeystore(), c.smtpdTlsKeystorePassword());
    }

    /** A loopback port that nothing listens on (connections are refused). */
    static int deadPort() throws IOException {
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        }
    }

    /** Sends one message and returns the queue id from the {@code 250 ... queued as} reply. */
    static String send(int smtpPort, String from, String rcpt, String message) {
        try (SmtpTestClient c = SmtpTestClient.connect(smtpPort)) {
            assertThat(c.replyCode()).isEqualTo(220);
            c.send("EHLO client.test\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("MAIL FROM:<" + from + ">\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("RCPT TO:<" + rcpt + ">\r\n");
            assertThat(c.replyCode()).isEqualTo(250);
            c.send("DATA\r\n");
            assertThat(c.replyCode()).isEqualTo(354);
            c.send(message + ".\r\n");
            String reply = c.readReply();
            assertThat(reply).startsWith("250 ");
            c.send("QUIT\r\n");
            c.readReply();
            return reply.substring(reply.lastIndexOf(' ') + 1).strip();
        }
    }

    static List<Path> files(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        } catch (IOException e) {
            return List.of(); // a file may vanish while listing; the next poll sees the settled state
        }
    }

    /** True when the queue holds no envelope and no body. */
    static boolean queueEmpty(Path queueDir) {
        for (String f : List.of("tmp", "body", "incoming", "active", "deferred")) {
            if (!files(queueDir.resolve(f)).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting for " + what);
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }
    }
}
