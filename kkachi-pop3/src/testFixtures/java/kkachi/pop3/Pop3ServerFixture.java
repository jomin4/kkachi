package kkachi.pop3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import kkachi.common.Authenticator;
import kkachi.common.PasswdFileUserDirectory;
import kkachi.common.PasswordHash;
import kkachi.store.MailboxStore;
import kkachi.store.MaildirMailboxes;

/** Starts a {@link Pop3Server} on a free loopback port for a test. */
public final class Pop3ServerFixture implements AutoCloseable {

    public static final String ALICE_PASSWORD = "alice-pw";
    public static final String BOB_PASSWORD = "bob-pw";

    // Hashing costs 600000 rounds, so it is done once for the whole test run.
    private static final String ALICE_HASH = PasswordHash.create(ALICE_PASSWORD.toCharArray());
    private static final String BOB_HASH = PasswordHash.create(BOB_PASSWORD.toCharArray());

    private final Pop3Server server;

    private Pop3ServerFixture(Pop3Server server) {
        this.server = server;
    }

    /** Loopback, free port, 5 s timeout, no failure delay, 3 failures allowed. */
    public static Pop3Config fastConfig() {
        return new Pop3Config(InetAddress.getLoopbackAddress(), 0, Duration.ofSeconds(5),
                Duration.ZERO, 3);
    }

    /**
     * Writes a users file with alice ({@value #ALICE_PASSWORD}), bob ({@value #BOB_PASSWORD})
     * and postmaster (empty password field, so nobody can log in) and returns its path.
     */
    public static Path writeUsers(Path dir) {
        return writeUsers(dir, "");
    }

    /** Like {@link #writeUsers(Path)}, with extra raw lines appended (each ends with a newline). */
    public static Path writeUsers(Path dir, String extraLines) {
        Path file = dir.resolve("users");
        String content = "alice@kkachi.test:" + ALICE_HASH + "\n"
                + "bob@kkachi.test:" + BOB_HASH + "\n"
                + "postmaster@kkachi.test:\n"
                + extraLines;
        try {
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return file;
    }

    public static Pop3ServerFixture start(Path mailRoot, Path usersFile) {
        return start(mailRoot, usersFile, fastConfig());
    }

    public static Pop3ServerFixture start(Path mailRoot, Path usersFile, Pop3Config config) {
        try {
            return start(config, PasswdFileUserDirectory.load(usersFile),
                    new MaildirMailboxes(mailRoot, MaildirMailboxes.defaultInfoSeparator()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Pop3ServerFixture start(Pop3Config config, Authenticator authenticator,
            MailboxStore store) {
        Pop3Server server = new Pop3Server(config, authenticator, store);
        try {
            server.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Pop3ServerFixture(server);
    }

    public Pop3Server server() {
        return server;
    }

    public int port() {
        return server.port();
    }

    public Pop3TestClient connect() {
        return Pop3TestClient.connect(port());
    }

    @Override
    public void close() {
        server.close();
    }
}
