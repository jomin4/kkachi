package kkachi.server;

import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kkachi.common.AddressSyntaxException;
import kkachi.common.ConfigException;
import kkachi.common.MailAddress;
import kkachi.common.PasswdFileUserDirectory;
import kkachi.common.net.Cidr;
import kkachi.pop3.Pop3Config;
import kkachi.queue.QueueConfig;
import kkachi.smtp.SmtpConfig;
import kkachi.store.MaildirMailboxes;

/**
 * Resolved settings of kkachi.conf (spec 6.2; v0.4 spec 6.1 for the submission keys). Relative paths
 * stay relative to the working directory (spec 6.1). {@link #toString()} shows the keystore password as
 * {@code ***} ({@link Secret}).
 */
public record KkachiConfig(
        String myhostname,
        List<String> mydestination,
        InetAddress inetInterfaces,
        int smtpdPort,
        long messageSizeLimit,
        int smtpdRecipientLimit,
        Duration smtpdTimeout,
        Path mailRoot,
        Path usersFile,
        Optional<Path> logFile,
        int pop3Port,
        Duration pop3Timeout,
        char maildirInfoSeparator,
        List<Cidr> mynetworks,
        Path queueDirectory,
        Duration minimalBackoffTime,
        Duration maximalBackoffTime,
        Duration maximalQueueLifetime,
        Duration queueRunDelay,
        int smtpClientPort,
        int defaultProcessLimit,
        int hopcountLimit,
        int submissionPort,
        Optional<Path> smtpdTlsKeystore,
        Secret smtpdTlsKeystorePassword) {

    public KkachiConfig {
        mydestination = List.copyOf(mydestination);
        mynetworks = List.copyOf(mynetworks);
    }

    private static final char BOM = '\uFEFF';
    private static final Set<String> KNOWN_KEYS = Set.of(
            "myhostname", "mydestination", "inet_interfaces", "smtpd_port",
            "message_size_limit", "smtpd_recipient_limit", "smtpd_timeout",
            "mail_root", "users_file", "log_file",
            "pop3_port", "pop3_timeout", "maildir_info_separator",
            "mynetworks", "queue_directory", "minimal_backoff_time", "maximal_backoff_time",
            "maximal_queue_lifetime", "queue_run_delay", "smtp_client_port", "default_process_limit",
            "hopcount_limit", "submission_port", "smtpd_tls_keystore", "smtpd_tls_keystore_password");
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");
    private static final Pattern TIMEOUT = Pattern.compile("(\\d+)([smh]?)");
    /** Queue times also take days (spec 6.2), like Postfix's {@code 5d}. */
    private static final Pattern QUEUE_TIME = Pattern.compile("(\\d+)([smhd]?)");
    private static final String DEFAULT_MYNETWORKS = "127.0.0.1/32, ::1/128";
    private static final Duration MAX_TIMEOUT = Duration.ofHours(24);
    private static final Duration MIN_POP3_TIMEOUT = Duration.ofMinutes(10);
    private static final String SEPARATORS = ":;!";
    /** The whole message is held in memory (a byte array), so stay far below 2 GiB. */
    private static final long MAX_MESSAGE_SIZE = 1L << 30;

    /** Reads kkachi.conf as UTF-8 (BOM and CRLF tolerated) and validates every value. */
    public static KkachiConfig load(Path confFile) throws IOException {
        String content = new String(Files.readAllBytes(confFile), StandardCharsets.UTF_8);
        if (!content.isEmpty() && content.charAt(0) == BOM) {
            content = content.substring(1);
        }
        String name = confFile.toString();
        prescan(name, content);
        Properties props = new Properties();
        try {
            props.load(new StringReader(content));
        } catch (IllegalArgumentException e) {
            throw new ConfigException(name + ": malformed escape sequence", e);
        }

        for (String key : props.stringPropertyNames()) {
            if (!KNOWN_KEYS.contains(key.strip())) {
                throw error(name, key, "unknown key");
            }
        }
        Properties p = new Properties();
        for (String key : props.stringPropertyNames()) {
            p.setProperty(key.strip(), props.getProperty(key).strip());
        }

        String destinations = p.getProperty("mydestination", "");
        if (destinations.isEmpty()) {
            throw error(name, "mydestination", "required and must not be empty");
        }
        List<String> mydestination = Arrays.stream(destinations.split(","))
                .map(s -> s.strip().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        if (mydestination.isEmpty()) {
            throw error(name, "mydestination", "required and must not be empty");
        }

        String logFile = p.getProperty("log_file", "");
        int smtpdPort = (int) number(name, p, "smtpd_port", 2525, 0, 65535);
        int pop3Port = (int) number(name, p, "pop3_port", 1110, 0, 65535);
        if (pop3Port != 0 && pop3Port == smtpdPort) {
            throw error(name, "pop3_port", "must differ from smtpd_port");
        }
        // RFC 6409 §3.1 names port 587; 2587 needs no admin rights. 0 picks a free port (tests).
        int submissionPort = (int) number(name, p, "submission_port", 2587, 0, 65535);
        // Spec 6.2: no keystore means no submission port; the file itself is read by TlsContexts at start.
        String keystore = p.getProperty("smtpd_tls_keystore", "");
        // Spec 6.2: a v0.3 file runs unchanged, so the port clash only matters when submission is on.
        boolean submissionOn = !keystore.isEmpty();
        if (submissionOn && submissionPort != 0 && submissionPort == smtpdPort) {
            throw error(name, "submission_port", "must differ from smtpd_port");
        }
        if (submissionOn && submissionPort != 0 && submissionPort == pop3Port) {
            throw error(name, "submission_port", "must differ from pop3_port");
        }
        Secret keystorePassword = Secret.of(p.getProperty("smtpd_tls_keystore_password", ""));
        if (!keystore.isEmpty() && keystorePassword.isEmpty()) {
            throw error(name, "smtpd_tls_keystore_password", "required when smtpd_tls_keystore is set");
        }
        if (keystore.isEmpty() && !keystorePassword.isEmpty()) {
            throw error(name, "smtpd_tls_keystore", "required when smtpd_tls_keystore_password is set");
        }
        Duration minimalBackoff = queueTime(name, p, "minimal_backoff_time", "300s", Duration.ofSeconds(1));
        Duration maximalBackoff = queueTime(name, p, "maximal_backoff_time", "4000s", Duration.ofSeconds(1));
        if (maximalBackoff.compareTo(minimalBackoff) < 0) {
            throw error(name, "maximal_backoff_time", "must not be less than minimal_backoff_time");
        }
        return new KkachiConfig(
                hostname(name, p.getProperty("myhostname", "localhost")),
                mydestination,
                parseInterface(name, p.getProperty("inet_interfaces", "127.0.0.1")),
                smtpdPort,
                number(name, p, "message_size_limit", 10240000L, 1, MAX_MESSAGE_SIZE),
                (int) number(name, p, "smtpd_recipient_limit", 100, 1, Integer.MAX_VALUE),
                timeout(name, "smtpd_timeout", p.getProperty("smtpd_timeout", "300"),
                        Duration.ofSeconds(1)),
                path(name, "mail_root", p.getProperty("mail_root", "./data/maildir")),
                path(name, "users_file", p.getProperty("users_file", "./config/users")),
                logFile.isEmpty() ? Optional.empty() : Optional.of(path(name, "log_file", logFile)),
                pop3Port,
                timeout(name, "pop3_timeout", p.getProperty("pop3_timeout", "10m"), MIN_POP3_TIMEOUT),
                separator(name, p.getProperty("maildir_info_separator")),
                mynetworks(name, p.getProperty("mynetworks", DEFAULT_MYNETWORKS)),
                path(name, "queue_directory", p.getProperty("queue_directory", "./data/queue")),
                minimalBackoff,
                maximalBackoff,
                // Zero is allowed: try once, then bounce (same as Postfix).
                queueTime(name, p, "maximal_queue_lifetime", "5d", Duration.ZERO),
                queueTime(name, p, "queue_run_delay", "300s", Duration.ofSeconds(1)),
                // RFC 5321 §4.5.4: 25 is the standard SMTP port of the receiving server.
                (int) number(name, p, "smtp_client_port", 25, 1, 65535),
                (int) number(name, p, "default_process_limit", 10, 1, Integer.MAX_VALUE),
                (int) number(name, p, "hopcount_limit", 50, 1, Integer.MAX_VALUE),
                submissionPort,
                keystore.isEmpty() ? Optional.empty() : Optional.of(path(name, "smtpd_tls_keystore", keystore)),
                keystorePassword);
    }

    /** Loads the users file and checks domains and postmaster against mydestination (spec 6.3). */
    public PasswdFileUserDirectory loadUsers() throws IOException {
        PasswdFileUserDirectory users = PasswdFileUserDirectory.load(usersFile);
        String file = usersFile.toString();
        for (MailAddress address : users.users()) {
            if (!mydestination.contains(address.domain().toLowerCase(Locale.ROOT))) {
                throw new ConfigException(file + ": " + address + ": domain is not in mydestination");
            }
        }
        for (String domain : mydestination) {
            // RFC 5321 section 4.5.1: postmaster must be accepted for every local domain.
            String postmaster = "postmaster@" + domain;
            if (users.users().stream().noneMatch(a -> a.key().equals(postmaster))) {
                throw new ConfigException(file + ": missing required user " + postmaster);
            }
        }
        return users;
    }

    public Pop3Config toPop3Config() {
        return new Pop3Config(inetInterfaces, pop3Port, pop3Timeout, Duration.ofSeconds(2), 3);
    }

    /** Queue manager settings; the file minimums were already checked by {@link #load}. */
    public QueueConfig toQueueConfig() {
        return new QueueConfig(myhostname, minimalBackoffTime, maximalBackoffTime, maximalQueueLifetime,
                queueRunDelay, defaultProcessLimit, hopcountLimit);
    }

    public SmtpConfig toSmtpConfig() {
        return new SmtpConfig(myhostname, inetInterfaces, smtpdPort, messageSizeLimit,
                smtpdTimeout, mydestination.get(0));
    }

    /** The receiving port's settings with the submission port number (spec 9: same host, limits and timeout). */
    public SmtpConfig toSubmissionSmtpConfig() {
        return new SmtpConfig(myhostname, inetInterfaces, submissionPort, messageSizeLimit,
                smtpdTimeout, mydestination.get(0));
    }

    /**
     * Rejects what Properties would silently accept: backslashes (escapes, line continuation,
     * Windows paths eaten) and repeated keys (last one would win).
     */
    private static void prescan(String file, String content) {
        List<String> lines = content.lines().toList();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).stripLeading();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            if (line.indexOf('\\') >= 0) {
                throw new ConfigException(file + ":" + (i + 1)
                        + ": backslash not allowed; use / as the path separator");
            }
            int end = 0;
            while (end < line.length() && "=: \t\f".indexOf(line.charAt(end)) < 0) {
                end++;
            }
            String key = line.substring(0, end);
            if (!seen.add(key)) {
                throw new ConfigException(file + ":" + (i + 1) + ": " + key + ": duplicate key");
            }
        }
    }

    private static Path path(String file, String key, String text) {
        try {
            return Path.of(text);
        } catch (InvalidPathException e) {
            throw new ConfigException(file + ": " + key + ": invalid path \"" + text + "\"", e);
        }
    }

    private static ConfigException error(String file, String key, String reason) {
        return new ConfigException(file + ": " + key + ": " + reason);
    }

    private static long number(String file, Properties p, String key, long def, long min, long max) {
        String text = p.getProperty(key);
        if (text == null) {
            return def;
        }
        long value;
        try {
            value = Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new ConfigException(file + ": " + key + ": not a number \"" + text + "\"", e);
        }
        if (value < min || value > max) {
            throw error(file, key, "must be between " + min + " and " + max);
        }
        return value;
    }

    /** myhostname goes into replies, headers and file names: same rules as an address domain. */
    private static String hostname(String file, String text) {
        try {
            MailAddress.parse("x@" + text);
        } catch (AddressSyntaxException e) {
            throw new ConfigException(file + ": myhostname: not a valid host name \"" + text + "\" ("
                    + e.getMessage() + ")", e);
        }
        return text;
    }

    /** Postfix style: plain seconds, or a number with s, m or h suffix. */
    private static Duration timeout(String file, String key, String text, Duration min) {
        Matcher m = TIMEOUT.matcher(text);
        if (!m.matches() || m.group(1).length() > 9) {
            throw error(file, key, "expected seconds or a number with s/m/h, got \"" + text + "\"");
        }
        long n = Long.parseLong(m.group(1));
        Duration d = switch (m.group(2)) {
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            default -> Duration.ofSeconds(n);
        };
        if (d.compareTo(min) < 0 || d.compareTo(MAX_TIMEOUT) > 0) {
            throw error(file, key, "must be between " + (min.toMinutes() >= 1 ? min.toMinutes() + "m" : min.toSeconds() + "s")
                    + " and 24h");
        }
        return d;
    }

    /**
     * Comma separated CIDR list (spec 6.2). Empty means nobody may relay. A network that covers every
     * address would turn the server into an open relay (RFC 5321 §7.1), so it is a startup error.
     */
    private static List<Cidr> mynetworks(String file, String text) {
        List<Cidr> result = new ArrayList<>();
        for (String part : text.split(",")) {
            String entry = part.strip();
            if (entry.isEmpty()) {
                continue;
            }
            Cidr cidr;
            try {
                cidr = Cidr.parse(entry);
            } catch (IllegalArgumentException e) {
                throw new ConfigException(file + ": mynetworks: " + e.getMessage(), e);
            }
            if (cidr.coversEverything()) {
                throw error(file, "mynetworks", entry + " would make an open relay");
            }
            result.add(cidr);
        }
        return List.copyOf(result);
    }

    /** Postfix style time with s, m, h or d suffix (plain number = seconds); no upper limit. */
    private static Duration queueTime(String file, Properties p, String key, String def, Duration min) {
        String text = p.getProperty(key, def);
        Matcher m = QUEUE_TIME.matcher(text);
        if (!m.matches() || m.group(1).length() > 9) {
            throw error(file, key, "expected seconds or a number with s/m/h/d, got \"" + text + "\"");
        }
        long n = Long.parseLong(m.group(1));
        Duration d = switch (m.group(2)) {
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            case "d" -> Duration.ofDays(n);
            default -> Duration.ofSeconds(n);
        };
        if (d.compareTo(min) < 0) {
            throw error(file, key, "must be at least " + min.toSeconds() + "s");
        }
        return d;
    }

    /** One of ':' ';' '!' (spec 6.2); ':' is invalid in NTFS file names, so it is refused on Windows. */
    private static char separator(String file, String text) {
        char def = MaildirMailboxes.defaultInfoSeparator();
        if (text == null) {
            return def;
        }
        if (text.length() != 1 || SEPARATORS.indexOf(text.charAt(0)) < 0) {
            throw error(file, "maildir_info_separator", "must be one of : ; ! but got \"" + text + "\"");
        }
        if (text.charAt(0) == ':' && def == ';') {
            throw error(file, "maildir_info_separator", "':' is not allowed on Windows (file names); use ; or !");
        }
        return text.charAt(0);
    }

    /** Accepts only IP literals so that no DNS lookup can happen at startup. */
    private static InetAddress parseInterface(String file, String text) {
        boolean literal = IPV6.matcher(text).matches();
        Matcher m = IPV4.matcher(text);
        if (m.matches()) {
            literal = true;
            for (int i = 1; i <= 4; i++) {
                if (Integer.parseInt(m.group(i)) > 255) {
                    literal = false;
                }
            }
        }
        if (!literal) {
            throw error(file, "inet_interfaces", "must be an IPv4 or IPv6 address, got \"" + text + "\"");
        }
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException e) {
            throw new ConfigException(file + ": inet_interfaces: invalid address \"" + text + "\"", e);
        }
    }
}
