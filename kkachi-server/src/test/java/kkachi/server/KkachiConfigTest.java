package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import kkachi.common.ConfigException;
import kkachi.common.net.Cidr;
import kkachi.pop3.Pop3Config;
import kkachi.queue.QueueConfig;
import kkachi.smtp.SmtpConfig;
import kkachi.store.MaildirMailboxes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KkachiConfigTest {

    private static Path write(Path dir, String name, String content) throws IOException {
        return Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
    }

    private static KkachiConfig load(Path dir, String conf) throws IOException {
        return KkachiConfig.load(write(dir, "kkachi.conf", conf));
    }

    @Test
    void appliesDefaults(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, "mydestination = kkachi.test\n");

        assertThat(c.myhostname()).isEqualTo("localhost");
        assertThat(c.mydestination()).containsExactly("kkachi.test");
        assertThat(c.inetInterfaces()).isEqualTo(InetAddress.getByName("127.0.0.1"));
        assertThat(c.smtpdPort()).isEqualTo(2525);
        assertThat(c.messageSizeLimit()).isEqualTo(10240000L);
        assertThat(c.smtpdRecipientLimit()).isEqualTo(100);
        assertThat(c.smtpdTimeout()).isEqualTo(Duration.ofSeconds(300));
        assertThat(c.mailRoot()).isEqualTo(Path.of("./data/maildir"));
        assertThat(c.usersFile()).isEqualTo(Path.of("./config/users"));
        assertThat(c.logFile()).isEqualTo(Optional.empty());
    }

    @Test
    void loadsCrlfBomAndTrailingSpaces(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d,
                "\uFEFFmydestination = kkachi.test, Other.Test  \r\nsmtpd_port = 2600 \r\n");

        assertThat(c.mydestination()).containsExactly("kkachi.test", "other.test");
        assertThat(c.smtpdPort()).isEqualTo(2600);
    }

    @Test
    void rejectsUnknownKey(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, "mydestinaton = x\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mydestinaton");
    }

    @Test
    void requiresMydestination(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, "smtpd_port = 2525\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mydestination");
        assertThatThrownBy(() -> load(d, "mydestination =  \n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mydestination");
    }

    @Test
    void rejectsBadNumber(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, "mydestination = kkachi.test\nsmtpd_port = abc\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_port");
    }

    @Test
    void rejectsOutOfRangeValues(@TempDir Path d) {
        String base = "mydestination = kkachi.test\n";
        assertThatThrownBy(() -> load(d, base + "smtpd_port = 65536\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("smtpd_port");
        assertThatThrownBy(() -> load(d, base + "message_size_limit = 0\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("message_size_limit");
        assertThatThrownBy(() -> load(d, base + "smtpd_recipient_limit = 0\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("smtpd_recipient_limit");
        assertThatThrownBy(() -> load(d, base + "smtpd_timeout = 0\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("smtpd_timeout");
        assertThatThrownBy(() -> load(d, base + "smtpd_timeout = 25h\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("smtpd_timeout");
    }

    @Test
    void messageSizeLimitIsCappedAtOneGibibyte(@TempDir Path d) throws IOException {
        String base = "mydestination = kkachi.test\n";
        assertThat(load(d, base + "message_size_limit = 1073741824\n").messageSizeLimit())
                .isEqualTo(1073741824L);
        assertThatThrownBy(() -> load(d, base + "message_size_limit = 1073741825\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("message_size_limit");
    }

    @Test
    void myhostnameMustBeAValidDomain(@TempDir Path d) throws IOException {
        String base = "mydestination = kkachi.test\n";
        assertThat(load(d, base + "myhostname = localhost\n").myhostname()).isEqualTo("localhost");
        assertThat(load(d, base + "myhostname = mail-1.kkachi.test\n").myhostname())
                .isEqualTo("mail-1.kkachi.test");
        for (String bad : new String[] {"mail*host", "mail host", "-mail.test", "mail..test", "메일.test"}) {
            assertThatThrownBy(() -> load(d, base + "myhostname = " + bad + "\n"))
                    .as(bad)
                    .isInstanceOf(ConfigException.class).hasMessageContaining("myhostname");
        }
    }

    @Test
    void parsesTimeoutSuffixes(@TempDir Path d) throws IOException {
        String base = "mydestination = kkachi.test\n";
        assertThat(load(d, base + "smtpd_timeout = 90s\n").smtpdTimeout())
                .isEqualTo(Duration.ofSeconds(90));
        assertThat(load(d, base + "smtpd_timeout = 5m\n").smtpdTimeout())
                .isEqualTo(Duration.ofMinutes(5));
        assertThat(load(d, base + "smtpd_timeout = 1h\n").smtpdTimeout())
                .isEqualTo(Duration.ofHours(1));
    }

    @Test
    void inetInterfacesAcceptsOnlyIpLiterals(@TempDir Path d) throws IOException {
        String base = "mydestination = kkachi.test\n";
        assertThat(load(d, base + "inet_interfaces = ::1\n").inetInterfaces().getHostAddress())
                .isEqualTo("0:0:0:0:0:0:0:1");
        assertThat(load(d, base + "inet_interfaces = 0.0.0.0\n").inetInterfaces()
                .isAnyLocalAddress()).isTrue();
        assertThatThrownBy(() -> load(d, base + "inet_interfaces = mail.example.test\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("inet_interfaces");
        assertThatThrownBy(() -> load(d, base + "inet_interfaces = 999.1.1.1\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("inet_interfaces");
    }

    @Test
    void logFileEmptyMeansNone(@TempDir Path d) throws IOException {
        String base = "mydestination = kkachi.test\n";
        assertThat(load(d, base + "log_file =\n").logFile()).isEmpty();
        assertThat(load(d, base + "log_file = ./kkachi.log\n").logFile())
                .contains(Path.of("./kkachi.log"));
    }

    @Test
    void toSmtpConfigMapsFields(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d,
                "myhostname = mail.kkachi.test\nmydestination = Kkachi.Test, other.test\n"
                        + "smtpd_port = 2600\nmessage_size_limit = 5000\nsmtpd_timeout = 2m\n");

        SmtpConfig s = c.toSmtpConfig();

        assertThat(s.hostname()).isEqualTo("mail.kkachi.test");
        assertThat(s.bindAddress()).isEqualTo(InetAddress.getByName("127.0.0.1"));
        assertThat(s.port()).isEqualTo(2600);
        assertThat(s.messageSizeLimit()).isEqualTo(5000L);
        assertThat(s.timeout()).isEqualTo(Duration.ofMinutes(2));
        assertThat(s.defaultDomain()).isEqualTo("kkachi.test");
    }

    private KkachiConfig withUsers(Path d, String users) throws IOException {
        Path usersFile = write(d, "users", users);
        return load(d, "mydestination = kkachi.test\nusers_file = "
                + usersFile.toString().replace('\\', '/') + "\n");
    }

    @Test
    void loadsValidUsers(@TempDir Path d) throws IOException {
        KkachiConfig c = withUsers(d, "Alice@kkachi.test:\npostmaster@kkachi.test:\n");

        assertThat(c.loadUsers().users()).hasSize(2);
    }

    @Test
    void usersMustBeInMydestination(@TempDir Path d) throws IOException {
        KkachiConfig c = withUsers(d, "carol@other.test:\npostmaster@kkachi.test:\n");

        assertThatThrownBy(c::loadUsers)
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("carol@other.test");
    }

    @Test
    void requiresPostmasterPerDomain(@TempDir Path d) throws IOException {
        KkachiConfig c = withUsers(d, "alice@kkachi.test:\n");

        assertThatThrownBy(c::loadUsers)
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("postmaster@kkachi.test");
    }

    @Test
    void backslashInValueRejected(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, "mydestination = kkachi.test\nmail_root = C:\\data\\mail\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(":2:")
                .hasMessageContaining("use /");
        assertThatThrownBy(() -> load(d, "mydestination = kkachi.test\\\nsmtpd_port = 1\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("backslash");
        assertThatThrownBy(() -> load(d, "mydestination = kkachi.test\nmyhostname = \\u12G4\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("backslash");
    }

    @Test
    void backslashInCommentIsFine(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, "# C:\\old\\path\n  ! also \\ comment\nmydestination = kkachi.test\n");

        assertThat(c.mydestination()).containsExactly("kkachi.test");
    }

    @Test
    void duplicateKeyRejected(@TempDir Path d) {
        assertThatThrownBy(() -> load(d,
                "mydestination = kkachi.test\ninet_interfaces = 127.0.0.1\ninet_interfaces=0.0.0.0\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(":3:")
                .hasMessageContaining("inet_interfaces")
                .hasMessageContaining("duplicate");
    }

    @Test
    void invalidPathRejectedNamesKey(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, "mydestination = kkachi.test\nmail_root = a\u0000b\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mail_root");
    }

    @Test
    void exampleConfigLoads() throws IOException {
        Path root = Path.of(System.getProperty("kkachi.rootDir"));
        KkachiConfig c = KkachiConfig.load(root.resolve("config/kkachi.conf"));
        // Relative paths belong to the working directory; point users at the repo root here.
        KkachiConfig atRoot = new KkachiConfig(c.myhostname(), c.mydestination(),
                c.inetInterfaces(), c.smtpdPort(), c.messageSizeLimit(), c.smtpdRecipientLimit(),
                c.smtpdTimeout(), c.mailRoot(), root.resolve(c.usersFile()), c.logFile(),
                c.pop3Port(), c.pop3Timeout(), c.maildirInfoSeparator(),
                c.mynetworks(), c.queueDirectory(), c.minimalBackoffTime(), c.maximalBackoffTime(),
                c.maximalQueueLifetime(), c.queueRunDelay(), c.smtpClientPort(), c.defaultProcessLimit(),
                c.hopcountLimit(), c.submissionPort(), c.smtpdTlsKeystore(), c.smtpdTlsKeystorePassword());

        assertThat(c.mydestination()).isEqualTo(List.of("kkachi.test"));
        assertThat(atRoot.loadUsers().users()).hasSize(3);
        // The example file spells out every v0.3 key with its default value.
        assertThat(c.mynetworks()).containsExactly(Cidr.parse("127.0.0.1/32"), Cidr.parse("::1/128"));
        assertThat(c.toQueueConfig()).isEqualTo(new QueueConfig(c.myhostname(), Duration.ofSeconds(300),
                Duration.ofSeconds(4000), Duration.ofDays(5), Duration.ofSeconds(300), 10, 50));
        assertThat(c.queueDirectory()).isEqualTo(Path.of("./data/queue"));
        assertThat(c.smtpClientPort()).isEqualTo(25);
        // v0.4: the example names the submission port; the keystore lines stay commented out.
        assertThat(c.submissionPort()).isEqualTo(2587);
        assertThat(c.smtpdTlsKeystore()).isEmpty();
        assertThat(c.smtpdTlsKeystorePassword().isEmpty()).isTrue();
    }

    private static final String BASE = "mydestination = kkachi.test\n";

    @Test
    void pop3Defaults(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE);

        assertThat(c.pop3Port()).isEqualTo(1110);
        assertThat(c.pop3Timeout()).isEqualTo(Duration.ofMinutes(10));
        assertThat(c.maildirInfoSeparator()).isEqualTo(MaildirMailboxes.defaultInfoSeparator());
        Pop3Config p = c.toPop3Config();
        assertThat(p.port()).isEqualTo(1110);
        assertThat(p.timeout()).isEqualTo(Duration.ofMinutes(10));
        assertThat(p.authFailureDelay()).isEqualTo(Duration.ofSeconds(2));
        assertThat(p.maxAuthFailures()).isEqualTo(3);
    }

    @Test
    void pop3TimeoutAcceptsMinutes(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "pop3_timeout = 15m\n").pop3Timeout()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void rejectsBadPop3Timeout(@TempDir Path d) {
        for (String bad : List.of("599", "25h")) {
            assertThatThrownBy(() -> load(d, BASE + "pop3_timeout = " + bad + "\n"))
                    .isInstanceOf(ConfigException.class)
                    .hasMessageContaining("pop3_timeout");
        }
    }

    @Test
    void rejectsBadSeparator(@TempDir Path d) {
        for (String bad : List.of("|", "::")) {
            assertThatThrownBy(() -> load(d, BASE + "maildir_info_separator = " + bad + "\n"))
                    .isInstanceOf(ConfigException.class)
                    .hasMessageContaining("maildir_info_separator");
        }
    }

    @Test
    void acceptsBangSeparator(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "maildir_info_separator = !\n").maildirInfoSeparator()).isEqualTo('!');
    }

    @Test
    void colonSeparatorRejectedOnWindows(@TempDir Path d) {
        assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"));
        assertThatThrownBy(() -> load(d, BASE + "maildir_info_separator = :\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("maildir_info_separator");
    }

    @Test
    void rejectsBadPop3Port(@TempDir Path d) {
        for (String bad : List.of("2525", "70000")) {
            assertThatThrownBy(() -> load(d, BASE + "pop3_port = " + bad + "\n"))
                    .isInstanceOf(ConfigException.class)
                    .hasMessageContaining("pop3_port");
        }
    }

    // ---- v0.3: relay and queue settings (spec 6.2) ----

    @Test
    void queueDefaults(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE);

        assertThat(c.mynetworks()).containsExactly(Cidr.parse("127.0.0.1/32"), Cidr.parse("::1/128"));
        assertThat(c.queueDirectory()).isEqualTo(Path.of("./data/queue"));
        assertThat(c.minimalBackoffTime()).isEqualTo(Duration.ofSeconds(300));
        assertThat(c.maximalBackoffTime()).isEqualTo(Duration.ofSeconds(4000));
        assertThat(c.maximalQueueLifetime()).isEqualTo(Duration.ofDays(5));
        assertThat(c.queueRunDelay()).isEqualTo(Duration.ofSeconds(300));
        assertThat(c.smtpClientPort()).isEqualTo(25);
        assertThat(c.defaultProcessLimit()).isEqualTo(10);
        assertThat(c.hopcountLimit()).isEqualTo(50);
    }

    @Test
    void toQueueConfigMapsFields(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE + "myhostname = mail.kkachi.test\nminimal_backoff_time = 10s\n"
                + "maximal_backoff_time = 1m\nmaximal_queue_lifetime = 2h\nqueue_run_delay = 5s\n"
                + "default_process_limit = 3\nhopcount_limit = 20\n");

        assertThat(c.toQueueConfig()).isEqualTo(new QueueConfig("mail.kkachi.test", Duration.ofSeconds(10),
                Duration.ofMinutes(1), Duration.ofHours(2), Duration.ofSeconds(5), 3, 20));
    }

    @Test
    void parsesDaySuffixForQueueTimes(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "maximal_queue_lifetime = 5d\n").maximalQueueLifetime())
                .isEqualTo(Duration.ofDays(5));
        // No 24h cap on queue times.
        assertThat(load(d, BASE + "maximal_backoff_time = 2d\n").maximalBackoffTime())
                .isEqualTo(Duration.ofDays(2));
        // The old timeout keys keep their s/m/h syntax and 24h cap.
        assertThatThrownBy(() -> load(d, BASE + "smtpd_timeout = 1d\n"))
                .isInstanceOf(ConfigException.class).hasMessageContaining("smtpd_timeout");
    }

    @Test
    void mynetworksParsesList(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "mynetworks = 10.0.0.0/8 , 192.168.1.5\n").mynetworks())
                .containsExactly(Cidr.parse("10.0.0.0/8"), Cidr.parse("192.168.1.5/32"));
    }

    @Test
    void mynetworksEmptyMeansNobodyRelays(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "mynetworks =\n").mynetworks()).isEmpty();
    }

    @Test
    void mynetworksRejectsOpenRelay(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, BASE + "mynetworks = 127.0.0.1/32, 0.0.0.0/0\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mynetworks: 0.0.0.0/0 would make an open relay");
        assertThatThrownBy(() -> load(d, BASE + "mynetworks = ::/0\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mynetworks: ::/0 would make an open relay");
    }

    @Test
    void mynetworksRejectsBadEntry(@TempDir Path d) {
        for (String bad : List.of("10.0.0", "10.0.0.0/33", "mail.example.test", "1.2.3.4/x")) {
            assertThatThrownBy(() -> load(d, BASE + "mynetworks = " + bad + "\n"))
                    .as(bad)
                    .isInstanceOf(ConfigException.class)
                    .hasMessageContaining("mynetworks");
        }
    }

    @Test
    void rejectsBadQueueValues(@TempDir Path d) {
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("minimal_backoff_time = 0", "minimal_backoff_time");
        bad.put("queue_run_delay = 0", "queue_run_delay");
        bad.put("minimal_backoff_time = 10m\nmaximal_backoff_time = 5m", "maximal_backoff_time");
        bad.put("maximal_queue_lifetime = 3w", "maximal_queue_lifetime");
        bad.put("smtp_client_port = 0", "smtp_client_port");
        bad.put("smtp_client_port = 65536", "smtp_client_port");
        bad.put("default_process_limit = 0", "default_process_limit");
        bad.put("hopcount_limit = 0", "hopcount_limit");
        for (Map.Entry<String, String> e : bad.entrySet()) {
            assertThatThrownBy(() -> load(d, BASE + e.getKey() + "\n"))
                    .as(e.getKey())
                    .isInstanceOf(ConfigException.class)
                    .hasMessageContaining(e.getValue());
        }
    }

    @Test
    void maximalQueueLifetimeZeroAllowed(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "maximal_queue_lifetime = 0\n").maximalQueueLifetime()).isZero();
    }

    @Test
    void equalBackoffTimesAllowed(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE + "minimal_backoff_time = 1s\nmaximal_backoff_time = 1s\n");
        assertThat(c.maximalBackoffTime()).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void queueDirectoryIsAPath(@TempDir Path d) throws IOException {
        assertThat(load(d, BASE + "queue_directory = ./q\n").queueDirectory()).isEqualTo(Path.of("./q"));
    }

    private static final String PASSWORD = "s3cret-pw";

    @Test
    void submissionDefaults(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE);

        assertThat(c.submissionPort()).isEqualTo(2587);
        assertThat(c.smtpdTlsKeystore()).isEmpty();
        assertThat(c.smtpdTlsKeystorePassword().isEmpty()).isTrue();
    }

    @Test
    void loadsKeystoreSettings(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE + "submission_port = 2600\nsmtpd_tls_keystore = ./data/tls/kkachi.p12\n"
                + "smtpd_tls_keystore_password = " + PASSWORD + "\n");

        assertThat(c.submissionPort()).isEqualTo(2600);
        assertThat(c.smtpdTlsKeystore()).contains(Path.of("./data/tls/kkachi.p12"));
        assertThat(c.smtpdTlsKeystorePassword()).isEqualTo(Secret.of(PASSWORD));
        assertThat(c.toSubmissionSmtpConfig().port()).isEqualTo(2600);
        assertThat(c.toSubmissionSmtpConfig()).isEqualTo(new SmtpConfig(c.myhostname(), c.inetInterfaces(),
                2600, c.messageSizeLimit(), c.smtpdTimeout(), "kkachi.test"));
    }

    @Test
    void submissionPortMustDiffer(@TempDir Path d) {
        String tls = "smtpd_tls_keystore = ./k.p12\nsmtpd_tls_keystore_password = " + PASSWORD + "\n";
        assertThatThrownBy(() -> load(d, BASE + tls + "smtpd_port = 2600\nsubmission_port = 2600\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("submission_port");
        assertThatThrownBy(() -> load(d, BASE + tls + "smtpd_port = 2587\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("submission_port");
        assertThatThrownBy(() -> load(d, BASE + tls + "pop3_port = 2600\nsubmission_port = 2600\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("submission_port");
        for (String bad : List.of("-1", "65536", "abc")) {
            assertThatThrownBy(() -> load(d, BASE + "submission_port = " + bad + "\n"))
                    .as(bad)
                    .isInstanceOf(ConfigException.class)
                    .hasMessageContaining("submission_port");
        }
    }

    @Test
    void submissionPortIsNotCheckedWithoutKeystore(@TempDir Path d) throws IOException {
        // Spec 6.2: a v0.3 file runs unchanged; without a keystore there is no submission port
        assertThat(load(d, BASE + "smtpd_port = 2587\n").smtpdPort()).isEqualTo(2587);
        assertThat(load(d, BASE + "pop3_port = 2587\n").pop3Port()).isEqualTo(2587);
        assertThat(load(d, BASE + "smtpd_port = 2600\nsubmission_port = 2600\n").smtpdPort())
                .isEqualTo(2600);
    }

    @Test
    void submissionPortZeroMayRepeat(@TempDir Path d) throws IOException {
        // 0 picks a free port each time (tests), so it never clashes.
        KkachiConfig c = load(d, BASE + "smtpd_port = 0\npop3_port = 0\nsubmission_port = 0\n");
        assertThat(c.submissionPort()).isZero();
    }

    @Test
    void keystoreWithoutPasswordIsError(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, BASE + "smtpd_tls_keystore = ./k.p12\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_tls_keystore_password");
        assertThatThrownBy(() -> load(d, BASE + "smtpd_tls_keystore = ./k.p12\nsmtpd_tls_keystore_password =\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_tls_keystore_password");
    }

    @Test
    void passwordWithoutKeystoreIsError(@TempDir Path d) {
        assertThatThrownBy(() -> load(d, BASE + "smtpd_tls_keystore_password = " + PASSWORD + "\n"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_tls_keystore");
    }

    @Test
    void toStringHidesKeystorePassword(@TempDir Path d) throws IOException {
        KkachiConfig c = load(d, BASE + "smtpd_tls_keystore = ./k.p12\nsmtpd_tls_keystore_password = "
                + PASSWORD + "\n");

        assertThat(c.toString()).contains("smtpdTlsKeystorePassword=***").doesNotContain(PASSWORD);
        assertThat(c.smtpdTlsKeystorePassword().toString()).isEqualTo("***");
    }

    @Test
    void errorMessagesNeverContainPassword(@TempDir Path d) {
        String pw = "smtpd_tls_keystore_password = " + PASSWORD + "\n";
        List<String> bad = List.of(
                BASE + pw,
                BASE + pw + "smtpd_port = 2600\nsubmission_port = 2600\nsmtpd_tls_keystore = ./k.p12\n",
                BASE + pw + "submission_port = 70000\nsmtpd_tls_keystore = ./k.p12\n",
                BASE + pw + "smtpd_tls_keystore = ./k.p12\nunknown_key = 1\n",
                BASE + pw + "smtpd_tls_keystore = ./k.p12\nsmtpd_tls_keystore_password = again\n");
        for (String conf : bad) {
            assertThatThrownBy(() -> load(d, conf))
                    .as(conf)
                    .isInstanceOf(ConfigException.class)
                    .satisfies(e -> assertThat(e.getMessage()).doesNotContain(PASSWORD));
        }
    }

    @Test
    void secretBehaviour() {
        Secret s = Secret.of("pw");
        char[] copy = s.chars();
        copy[0] = 'x';
        assertThat(s.chars()).containsExactly('p', 'w');
        assertThat(s).isEqualTo(Secret.of("pw")).hasSameHashCodeAs(Secret.of("pw")).isNotEqualTo(Secret.of("pW"));
        assertThat(s.isEmpty()).isFalse();
        assertThat(Secret.of("").isEmpty()).isTrue();
        assertThat(s).hasToString("***");
    }
}
