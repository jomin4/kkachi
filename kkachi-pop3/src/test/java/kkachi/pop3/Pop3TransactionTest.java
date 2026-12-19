package kkachi.pop3;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;
import kkachi.common.Authenticator;
import kkachi.common.MailAddress;
import kkachi.common.net.MessageWriter;
import kkachi.store.Mailbox;
import kkachi.store.MailboxMessage;
import kkachi.store.MailboxStore;
import kkachi.store.MaildirMailboxes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pop3TransactionTest {

    private static final String NAME_A = "1734410000.M1P1Q7.mail.kkachi.test";
    private static final String NAME_B = "1734420000.M1P1Q1.mail.kkachi.test";
    private static final String CONTENT_A =
            "Subject: a\r\n\r\nfirst line\r\n.dot line\r\nlast line\r\n";
    private static final String CONTENT_B = "Subject: b\r\n\r\nsecond\r\n";

    @TempDir
    Path dir;

    private Path mailRoot;
    private Path newDir;
    private Path curDir;
    private Path fileA;
    private Path fileB;
    private Pop3ServerFixture fixture;

    @BeforeEach
    void setUp() throws IOException {
        mailRoot = dir.resolve("mail");
        newDir = mailRoot.resolve("kkachi.test/alice/new");
        curDir = mailRoot.resolve("kkachi.test/alice/cur");
        Files.createDirectories(newDir);
        Files.createDirectories(curDir);
        fileA = writeMail(NAME_A, CONTENT_A);
        fileB = writeMail(NAME_B, CONTENT_B);
        fixture = Pop3ServerFixture.start(mailRoot, Pop3ServerFixture.writeUsers(dir));
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    private Path writeMail(String base, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.ISO_8859_1);
        Path file = newDir.resolve(base + ",S=" + bytes.length);
        Files.write(file, bytes);
        return file;
    }

    private static String uidl(String base, String content) {
        return base + ",S=" + content.length();
    }

    private static String login(Pop3TestClient c, String user, String password) {
        c.readLine();
        c.send("USER " + user + "\r\n");
        c.readLine();
        c.send("PASS " + password + "\r\n");
        return c.readLine();
    }

    private static String cmd(Pop3TestClient c, String command) {
        c.send(command + "\r\n");
        return c.readLine();
    }

    private Pop3TestClient loginAlice() {
        Pop3TestClient c = fixture.connect();
        assertThat(login(c, "alice@kkachi.test", "alice-pw")).isEqualTo("+OK 2 messages");
        return c;
    }

    private long mailCount() throws IOException {
        long n = 0;
        for (Path d : List.of(newDir, curDir)) {
            try (Stream<Path> s = Files.list(d)) {
                n += s.count();
            }
        }
        return n;
    }

    private boolean existsInCur(String base) throws IOException {
        try (Stream<Path> s = Files.list(curDir)) {
            return s.anyMatch(p -> p.getFileName().toString().startsWith(base));
        }
    }

    /** Logs in again, waiting for the server to release the lock of the previous session. */
    private Pop3TestClient loginAgain() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Pop3TestClient c = fixture.connect();
            String reply = login(c, "alice@kkachi.test", "alice-pw");
            if (reply.startsWith("+OK")) {
                assertThat(reply).isEqualTo("+OK 2 messages");
                return c;
            }
            c.close();
            Thread.sleep(50);
        }
        throw new AssertionError("could not log in again");
    }

    @Test
    void statListUidl() {
        int a = CONTENT_A.length();
        int b = CONTENT_B.length();
        try (Pop3TestClient c = loginAlice()) {
            assertThat(cmd(c, "STAT")).isEqualTo("+OK 2 " + (a + b));
            c.send("LIST\r\n");
            assertThat(c.readLine()).isEqualTo("+OK");
            assertThat(c.readMultiline()).containsExactly("1 " + a, "2 " + b);
            assertThat(cmd(c, "LIST 2")).isEqualTo("+OK 2 " + b);
            c.send("UIDL\r\n");
            assertThat(c.readLine()).isEqualTo("+OK");
            assertThat(c.readMultiline()).containsExactly("1 " + uidl(NAME_A, CONTENT_A),
                    "2 " + uidl(NAME_B, CONTENT_B));
            assertThat(cmd(c, "UIDL 1")).isEqualTo("+OK 1 " + uidl(NAME_A, CONTENT_A));
        }
    }

    @Test
    void loginReportsCountAndMovesToCur() throws IOException {
        try (Pop3TestClient c = loginAlice()) {
            assertThat(c).isNotNull();
            try (Stream<Path> s = Files.list(newDir)) {
                assertThat(s.count()).isZero();
            }
            try (Stream<Path> s = Files.list(curDir)) {
                assertThat(s.map(p -> p.getFileName().toString())).hasSize(2)
                        .allMatch(n -> n.endsWith(MaildirMailboxes.defaultInfoSeparator() + "2,"));
            }
        }
    }

    @Test
    void retrSendsStuffedBytes() throws IOException {
        try (Pop3TestClient c = loginAlice()) {
            c.send("RETR 1\r\n");
            assertThat(c.readLine()).isEqualTo("+OK message follows");
            byte[] body = c.readMultilineBytes();
            ByteArrayOutputStream expected = new ByteArrayOutputStream();
            MessageWriter.write(new ByteArrayInputStream(
                    CONTENT_A.getBytes(StandardCharsets.ISO_8859_1)), expected);
            assertThat(body).isEqualTo(expected.toByteArray());
            assertThat(new String(body, StandardCharsets.ISO_8859_1)).contains("\r\n..dot line\r\n");
        }
    }

    @Test
    void retrConvertsBareLf() throws IOException {
        Files.delete(fileA);
        Files.delete(fileB);
        writeMail("1734430000.M1P1Q2.mail.kkachi.test", "Subject: lf\n\nbody\n");
        try (Pop3TestClient c = fixture.connect()) {
            assertThat(login(c, "alice@kkachi.test", "alice-pw")).isEqualTo("+OK 1 messages");
            c.send("RETR 1\r\n");
            assertThat(c.readLine()).isEqualTo("+OK message follows");
            String body = new String(c.readMultilineBytes(), StandardCharsets.ISO_8859_1);
            assertThat(body).isEqualTo("Subject: lf\r\n\r\nbody\r\n.\r\n");
        }
    }

    @Test
    void deleIsOnlyAMarkUntilQuit() throws IOException {
        int b = CONTENT_B.length();
        try (Pop3TestClient c = loginAlice()) {
            assertThat(cmd(c, "DELE 1")).isEqualTo("+OK message 1 deleted");
            assertThat(cmd(c, "LIST 1")).isEqualTo("-ERR no such message");
            assertThat(cmd(c, "RETR 1")).isEqualTo("-ERR no such message");
            assertThat(cmd(c, "DELE 1")).isEqualTo("-ERR no such message");
            assertThat(cmd(c, "UIDL 1")).isEqualTo("-ERR no such message");
            assertThat(cmd(c, "STAT")).isEqualTo("+OK 1 " + b);
            c.send("LIST\r\n");
            assertThat(c.readLine()).isEqualTo("+OK");
            assertThat(c.readMultiline()).containsExactly("2 " + b);
            assertThat(mailCount()).isEqualTo(2);
            assertThat(cmd(c, "QUIT")).isEqualTo("+OK bye");
            assertThat(c.isClosedByServer()).isTrue();
        }
        assertThat(existsInCur(NAME_A)).isFalse();
        assertThat(existsInCur(NAME_B)).isTrue();
    }

    @Test
    void rsetUnmarks() throws IOException {
        try (Pop3TestClient c = loginAlice()) {
            assertThat(cmd(c, "DELE 1")).isEqualTo("+OK message 1 deleted");
            assertThat(cmd(c, "RSET")).startsWith("+OK");
            assertThat(cmd(c, "STAT")).startsWith("+OK 2 ");
            assertThat(cmd(c, "QUIT")).isEqualTo("+OK bye");
            assertThat(c.isClosedByServer()).isTrue();
        }
        assertThat(existsInCur(NAME_A)).isTrue();
        assertThat(existsInCur(NAME_B)).isTrue();
    }

    @Test
    void disconnectWithoutQuitDeletesNothing() throws Exception {
        try (Pop3TestClient c = loginAlice()) {
            assertThat(cmd(c, "DELE 1")).isEqualTo("+OK message 1 deleted");
        }
        try (Pop3TestClient again = loginAgain()) {
            assertThat(again).isNotNull();
            assertThat(mailCount()).isEqualTo(2);
        }
    }

    @Test
    void disconnectDuringRetrReleasesLock() throws Exception {
        Files.delete(fileB);
        byte[] big = ("Subject: big\r\n\r\n" + "0123456789abcdef".repeat(65536))
                .getBytes(StandardCharsets.ISO_8859_1);
        Path bigFile = newDir.resolve("1734440000.M1P1Q3.mail.kkachi.test,S=" + big.length);
        Files.write(bigFile, big);
        Files.delete(fileA);
        try (Pop3TestClient c = fixture.connect()) {
            assertThat(login(c, "alice@kkachi.test", "alice-pw")).isEqualTo("+OK 1 messages");
            c.send("RETR 1\r\n");
            assertThat(c.readLine()).isEqualTo("+OK message follows");
            c.readLine(); // a few bytes, then drop the connection mid-transfer
        }
        for (int i = 0; ; i++) {
            Pop3TestClient c = fixture.connect();
            String reply = login(c, "alice@kkachi.test", "alice-pw");
            c.close();
            if (reply.equals("+OK 1 messages")) {
                break;
            }
            if (i >= 100) {
                throw new AssertionError("lock not released: " + reply);
            }
            Thread.sleep(50);
        }
        assertThat(mailCount()).isEqualTo(1);
    }

    @Test
    void badMessageNumbers() {
        try (Pop3TestClient c = loginAlice()) {
            for (String bad : List.of("RETR 0", "RETR 3", "RETR x", "RETR +1", "RETR 01x",
                    "LIST -1", "DELE", "DELE 99999999999999999999")) {
                assertThat(cmd(c, bad)).as(bad).startsWith("-ERR");
            }
            assertThat(cmd(c, "NOOP")).isEqualTo("+OK");
        }
    }

    @Test
    void userPassInTransaction() {
        try (Pop3TestClient c = loginAlice()) {
            assertThat(cmd(c, "USER x")).startsWith("-ERR");
            assertThat(cmd(c, "PASS x")).startsWith("-ERR");
        }
    }

    @Test
    void emptyMailbox() {
        try (Pop3TestClient c = fixture.connect()) {
            assertThat(login(c, "bob@kkachi.test", "bob-pw")).isEqualTo("+OK 0 messages");
            assertThat(cmd(c, "STAT")).isEqualTo("+OK 0 0");
            assertThat(cmd(c, "LIST")).startsWith("+OK");
            assertThat(c.readMultiline()).isEmpty();
            assertThat(cmd(c, "QUIT")).isEqualTo("+OK bye");
        }
    }

    @Test
    void quitReportsPartialFailure() {
        MailboxMessage m = new MailboxMessage("u1", 5, Path.of("x"));
        Mailbox box = new Mailbox() {
            @Override
            public List<MailboxMessage> messages() {
                return List.of(m);
            }

            @Override
            public int movedToCur() {
                return 0;
            }

            @Override
            public InputStream openContent(MailboxMessage msg) {
                return InputStream.nullInputStream();
            }

            @Override
            public int commit(Collection<MailboxMessage> toDelete) {
                return 1;
            }

            @Override
            public void close() {}
        };
        MailboxStore store = user -> box;
        Authenticator auth = (login, pw) -> Optional.of(new MailAddress("alice", "kkachi.test"));
        try (Pop3ServerFixture fake = Pop3ServerFixture.start(Pop3ServerFixture.fastConfig(),
                auth, store);
                Pop3TestClient c = fake.connect()) {
            assertThat(login(c, "alice@kkachi.test", "x")).isEqualTo("+OK 1 messages");
            assertThat(cmd(c, "DELE 1")).isEqualTo("+OK message 1 deleted");
            assertThat(cmd(c, "QUIT")).isEqualTo("-ERR some deleted messages not removed");
        }
    }

    @Test
    void readFailureAfterOkIsLoggedAndClosesConnection() {
        MailboxMessage m = new MailboxMessage("u1", 5, Path.of("x"));
        Mailbox box = new Mailbox() {
            @Override
            public List<MailboxMessage> messages() {
                return List.of(m);
            }

            @Override
            public int movedToCur() {
                return 0;
            }

            @Override
            public InputStream openContent(MailboxMessage msg) {
                return new InputStream() {
                    private int n;

                    @Override
                    public int read() throws IOException {
                        if (n++ < 5) {
                            return 'a';
                        }
                        throw new IOException("disk fault");
                    }
                };
            }

            @Override
            public int commit(Collection<MailboxMessage> toDelete) {
                return 0;
            }

            @Override
            public void close() {}
        };
        MailboxStore store = user -> box;
        Authenticator auth = (login, pw) -> Optional.of(new MailAddress("alice", "kkachi.test"));
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING) {
                    warnings.add(new SimpleFormatter().formatMessage(record));
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger log = Logger.getLogger("pop3d");
        log.addHandler(handler);
        Pop3ServerFixture fake = Pop3ServerFixture.start(Pop3ServerFixture.fastConfig(),
                auth, store);
        try {
            try (Pop3TestClient c = fake.connect()) {
                assertThat(login(c, "alice@kkachi.test", "x")).isEqualTo("+OK 1 messages");
                c.send("RETR 1\r\n");
                assertThat(c.readLine()).isEqualTo("+OK message follows");
                assertThat(c.isClosedByServer()).isTrue();
            }
            fake.close(); // waits for the session, so the record has been published
        } finally {
            log.removeHandler(handler);
        }
        assertThat(warnings).anyMatch(w -> w.contains("cannot read message 1"));
    }
}
