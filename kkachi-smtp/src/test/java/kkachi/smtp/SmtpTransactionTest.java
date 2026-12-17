package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SmtpTransactionTest {

    private static final String MSG = "Subject: hi\r\n\r\nhello\r\n.\r\n";

    @TempDir Path mailRoot;

    private SmtpServerFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = SmtpServerFixture.start(mailRoot);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    private static SmtpTestClient greeted(SmtpServerFixture f, String verb) {
        SmtpTestClient c = f.connect();
        c.readReply();
        c.send(verb + " c.test\r\n");
        c.readReply();
        return c;
    }

    private SmtpTestClient greeted() {
        return greeted(fixture, "EHLO");
    }

    private static String cmd(SmtpTestClient c, String line) {
        c.send(line + "\r\n");
        return c.readReply();
    }

    private static void sendMail(SmtpTestClient c, String rcpt) {
        assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
        assertThat(cmd(c, "RCPT TO:<" + rcpt + ">")).startsWith("250");
        assertThat(cmd(c, "DATA")).startsWith("354");
    }

    private Path newDir(String user) {
        return mailRoot.resolve("kkachi.test").resolve(user).resolve("new");
    }

    private static List<Path> files(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    private static String read(Path p) throws IOException {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    void deliversMail() throws IOException {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250 2.1.0");
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("250 2.1.5");
            assertThat(cmd(c, "DATA")).startsWith("354");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250 2.0.0 Ok: queued as ");
        }
        List<Path> files = files(newDir("alice"));
        assertThat(files).hasSize(1);
        String content = read(files.get(0));
        assertThat(content).startsWith("Return-Path: <s@other.test>\r\nReceived: from c.test ([127.0.0.1])\r\n");
        assertThat(content).endsWith("Subject: hi\r\n\r\nhello\r\n");
    }

    @Test
    void queueIdInReplyMatchesReceivedHeader() throws IOException {
        String reply;
        try (SmtpTestClient c = greeted()) {
            sendMail(c, "alice@kkachi.test");
            c.send(MSG);
            reply = c.readReply();
        }
        String id = reply.substring(reply.indexOf("queued as ") + "queued as ".length()).trim();
        assertThat(id).matches("[0-9A-F]+");
        assertThat(read(files(newDir("alice")).get(0))).contains("with ESMTP id " + id + "\r\n");
    }

    @Test
    void rcptBeforeMail() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("503 5.5.1");
        }
    }

    @Test
    void mailBeforeHelo() {
        try (SmtpTestClient c = fixture.connect()) {
            c.readReply();
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("503");
        }
    }

    @Test
    void nestedMail() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("503 5.5.1");
        }
    }

    @Test
    void dataWithoutRecipients() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "DATA")).startsWith("503");
        }
    }

    @Test
    void dataAfterAllRejected() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<x@other.test>")).startsWith("554");
            assertThat(cmd(c, "DATA")).startsWith("503");
        }
    }

    @Test
    void rejectedRcptKeepsTransaction() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<x@other.test>")).startsWith("554");
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("250");
            assertThat(cmd(c, "DATA")).startsWith("354");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250");
        }
    }

    @Test
    void sizeParamTooLarge() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test> SIZE=99999999")).startsWith("552 5.3.4");
        }
    }

    @Test
    void unknownMailParam() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test> FOO=1")).startsWith("555 5.5.4");
        }
    }

    @Test
    void badMailSyntax() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:s@other.test")).startsWith("501 5.1.7");
        }
    }

    @Test
    void badRcptSyntax() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<a b@kkachi.test>")).startsWith("501 5.1.3");
        }
    }

    @Test
    void rsetResetsTransaction() {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("250");
            assertThat(cmd(c, "RSET")).startsWith("250");
            assertThat(cmd(c, "DATA")).startsWith("503");
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
        }
    }

    @Test
    void messageTooLarge() throws IOException {
        SmtpConfig base = SmtpServerFixture.defaultConfig();
        SmtpConfig small = new SmtpConfig(base.hostname(), base.bindAddress(), 0, 100,
                base.timeout(), base.defaultDomain());
        try (SmtpServerFixture f = SmtpServerFixture.start(mailRoot, small);
                SmtpTestClient c = greeted(f, "EHLO")) {
            sendMail(c, "alice@kkachi.test");
            c.send("x".repeat(198) + "\r\n.\r\n");
            assertThat(c.readReply()).startsWith("552 5.3.4");
            assertThat(cmd(c, "NOOP")).startsWith("250");
        }
        assertThat(files(newDir("alice"))).isEmpty();
    }

    @Test
    void bareLfRejected() throws IOException {
        try (SmtpTestClient c = greeted()) {
            sendMail(c, "alice@kkachi.test");
            c.send("a\nb\r\n.\r\n");
            assertThat(c.readReply()).startsWith("550 5.6.0");
        }
        assertThat(files(newDir("alice"))).isEmpty();
    }

    @Test
    void smugglingAfterBareLfDotIsOneRejectedMessage() throws IOException {
        try (SmtpTestClient c = greeted()) {
            c.send("MAIL FROM:<s@other.test>\r\nRCPT TO:<alice@kkachi.test>\r\nDATA\r\n");
            assertThat(c.readReply()).startsWith("250");
            assertThat(c.readReply()).startsWith("250");
            assertThat(c.readReply()).startsWith("354");
            c.send("hello\n.\r\nMAIL FROM:<x@other.test>\r\nRCPT TO:<bob@kkachi.test>\r\nDATA\r\n"
                    + "smuggled\r\n.\r\n");
            assertThat(c.readReply()).startsWith("550 5.6.0 ");
            // the very next reply must answer NOOP: nothing after the fake marker ran as a command
            assertThat(cmd(c, "NOOP")).isEqualTo("250 2.0.0 Ok\r\n");
        }
        assertThat(files(newDir("alice"))).isEmpty();
        assertThat(files(newDir("bob"))).isEmpty();
    }

    @Test
    void dotStuffedLineStored() throws IOException {
        try (SmtpTestClient c = greeted()) {
            sendMail(c, "alice@kkachi.test");
            c.send("..x\r\n.\r\n");
            assertThat(c.readReply()).startsWith("250");
        }
        assertThat(read(files(newDir("alice")).get(0))).endsWith("\r\n.x\r\n");
    }

    @Test
    void twoRecipientsTwoCopies() throws IOException {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<bob@kkachi.test>")).startsWith("250");
            assertThat(cmd(c, "DATA")).startsWith("354");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250");
        }
        assertThat(read(files(newDir("alice")).get(0))).contains("for <alice@kkachi.test>;");
        assertThat(read(files(newDir("bob")).get(0))).contains("for <bob@kkachi.test>;");
        assertThat(files(newDir("alice"))).hasSize(1);
        assertThat(files(newDir("bob"))).hasSize(1);
    }

    @Test
    void duplicateRecipientStoredOnce() throws IOException {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<s@other.test>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("250 2.1.5");
            assertThat(cmd(c, "RCPT TO:<ALICE@kkachi.test>")).startsWith("250 2.1.5");
            assertThat(cmd(c, "DATA")).startsWith("354");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250");
        }
        assertThat(files(newDir("alice"))).hasSize(1);
    }

    @Test
    void storeFailureGives451() {
        MailStore failing = new MailStore() {
            @Override
            public List<Path> deliver(Delivery delivery) throws MailStoreException {
                throw new MailStoreException("disk full", new IOException("disk full"));
            }
        };
        try (SmtpServerFixture f = SmtpServerFixture.start(SmtpServerFixture.defaultConfig(), failing);
                SmtpTestClient c = greeted(f, "EHLO")) {
            sendMail(c, "alice@kkachi.test");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("451 4.3.0");
            assertThat(cmd(c, "NOOP")).startsWith("250");
        }
    }

    @Test
    void secondMailOnSameConnection() throws IOException {
        try (SmtpTestClient c = greeted()) {
            for (int i = 0; i < 2; i++) {
                sendMail(c, "alice@kkachi.test");
                c.send(MSG);
                assertThat(c.readReply()).startsWith("250");
            }
        }
        assertThat(files(newDir("alice"))).hasSize(2);
    }

    @Test
    void heloSessionUsesSmtpKeyword() throws IOException {
        try (SmtpTestClient c = greeted(fixture, "HELO")) {
            sendMail(c, "alice@kkachi.test");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250");
        }
        assertThat(read(files(newDir("alice")).get(0))).contains("with SMTP id ");
    }

    @Test
    void nullSenderAccepted() throws IOException {
        try (SmtpTestClient c = greeted()) {
            assertThat(cmd(c, "MAIL FROM:<>")).startsWith("250");
            assertThat(cmd(c, "RCPT TO:<alice@kkachi.test>")).startsWith("250");
            assertThat(cmd(c, "DATA")).startsWith("354");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250");
        }
        assertThat(read(files(newDir("alice")).get(0))).startsWith("Return-Path: <>\r\n");
    }

    @Test
    void disconnectDuringDataLeavesNothing() throws Exception {
        try (SmtpTestClient c = greeted()) {
            sendMail(c, "alice@kkachi.test");
            c.send("abc\r\n");
        }
        // Give the server up to ~2s to notice the EOF and clean up, then check nothing is left.
        Path user = mailRoot.resolve("kkachi.test").resolve("alice");
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (System.nanoTime() < deadline && !files(user.resolve("tmp")).isEmpty()) {
            Thread.sleep(50);
        }
        Thread.sleep(300);
        assertThat(files(user.resolve("tmp"))).isEmpty();
        assertThat(files(user.resolve("new"))).isEmpty();
    }

    @Test
    void pipelinedDataNotLost() {
        try (SmtpTestClient c = greeted()) {
            c.send("MAIL FROM:<s@other.test>\r\nRCPT TO:<alice@kkachi.test>\r\nDATA\r\n");
            assertThat(c.readReply()).startsWith("250");
            assertThat(c.readReply()).startsWith("250");
            assertThat(c.readReply()).startsWith("354");
            c.send(MSG);
            assertThat(c.readReply()).startsWith("250");
        }
    }

    @Test
    void utf8BodyStoredByteExact() throws IOException {
        byte[] body = "Subject: 안녕\r\n\r\n까치\r\n".getBytes(StandardCharsets.UTF_8);
        try (SmtpTestClient c = greeted()) {
            sendMail(c, "alice@kkachi.test");
            c.sendBytes(body);
            c.send(".\r\n");
            assertThat(c.readReply()).startsWith("250");
        }
        byte[] stored = Files.readAllBytes(files(newDir("alice")).get(0));
        byte[] tail = java.util.Arrays.copyOfRange(stored, stored.length - body.length, stored.length);
        assertThat(tail).isEqualTo(body);
    }

    @Test
    void concurrentDeliveriesToSameUser() throws Exception {
        CountDownLatch bothInData = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> results = List.of(
                    pool.submit(() -> deliverWhenBothReady(bothInData)),
                    pool.submit(() -> deliverWhenBothReady(bothInData)));
            for (Future<String> r : results) {
                assertThat(r.get(10, TimeUnit.SECONDS)).startsWith("250");
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(files(newDir("alice"))).hasSize(2);
    }

    private String deliverWhenBothReady(CountDownLatch bothInData) throws InterruptedException {
        try (SmtpTestClient c = greeted()) {
            sendMail(c, "alice@kkachi.test");
            bothInData.countDown();
            bothInData.await(5, TimeUnit.SECONDS);
            c.send(MSG);
            return c.readReply();
        }
    }
}
