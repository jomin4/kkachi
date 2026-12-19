package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import kkachi.store.Delivery;
import kkachi.store.MailStore;
import kkachi.store.MailStoreException;
import kkachi.store.MaildirStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Server lifecycle: graceful shutdown during a delivery (spec 7.5, 8.1) and the accept loop. */
class SmtpShutdownTest {

    private static final String MSG = "Subject: hi\r\n\r\nhello\r\n.\r\n";
    private static final Duration LIMIT = Duration.ofSeconds(15);

    @TempDir Path mailRoot;

    /** Delegates to a real MaildirStore, but only once {@link #release} is opened. */
    private static final class BlockingStore implements MailStore {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch completed = new CountDownLatch(1);
        final AtomicReference<Delivery> seen = new AtomicReference<>();
        private final MailStore delegate;

        BlockingStore(MailStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<Path> deliver(Delivery delivery) throws MailStoreException {
            seen.set(delivery);
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new MailStoreException("interrupted", e);
            }
            List<Path> paths = delegate.deliver(delivery);
            completed.countDown();
            return paths;
        }
    }

    private BlockingStore blockingStore() {
        return new BlockingStore(new MaildirStore(mailRoot, "mail.kkachi.test"));
    }

    private static void sendUpToDataEnd(SmtpTestClient c, String... rcpts) {
        c.readReply();
        c.send("EHLO c.test\r\n");
        c.readReply();
        c.send("MAIL FROM:<s@other.test>\r\n");
        assertThat(c.readReply()).startsWith("250");
        for (String rcpt : rcpts) {
            c.send("RCPT TO:<" + rcpt + ">\r\n");
            assertThat(c.readReply()).startsWith("250");
        }
        c.send("DATA\r\n");
        assertThat(c.readReply()).startsWith("354");
        c.send(MSG);
    }

    /** Starts server.close() on its own thread and returns once that thread blocks or ends. */
    private static Thread closeInBackground(SmtpServer server) {
        Thread closer = Thread.ofPlatform().name("test-closer").start(server::close);
        while (true) {
            Thread.State s = closer.getState();
            if (s == Thread.State.TIMED_WAITING || s == Thread.State.WAITING
                    || s == Thread.State.TERMINATED) {
                return closer;
            }
            Thread.onSpinWait();
        }
    }

    private List<Path> newFiles(String user) throws IOException {
        Path dir = mailRoot.resolve("kkachi.test").resolve(user).resolve("new");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    @Test
    void replyToDataComesBefore421AndCloseWaitsForSession() {
        assertTimeoutPreemptively(LIMIT, () -> {
            BlockingStore store = blockingStore();
            try (SmtpServerFixture f = SmtpServerFixture.start(SmtpServerFixture.defaultConfig(), store);
                    SmtpTestClient c = f.connect()) {
                sendUpToDataEnd(c, "alice@kkachi.test");
                store.entered.await();

                Thread closer = closeInBackground(f.server());
                assertThat(closer.isAlive()).as("close() waits for the delivery").isTrue();
                store.release.countDown();

                assertThat(c.readReply()).startsWith("250 2.0.0 Ok: queued as ");
                assertThat(c.readReply()).startsWith("421 4.3.2");
                assertThat(c.isClosedByServer()).isTrue();
                closer.join();
                assertThat(store.completed.getCount()).isZero();
            }
            assertThat(newFiles("alice")).hasSize(1);
        });
    }

    @Test
    void closeLetsMultiRecipientDeliveryFinishEvenAfterSocketIsClosed() {
        assertTimeoutPreemptively(LIMIT, () -> {
            BlockingStore store = blockingStore();
            try (SmtpServerFixture f = SmtpServerFixture.start(SmtpServerFixture.defaultConfig(), store);
                    SmtpTestClient c = f.connect()) {
                sendUpToDataEnd(c, "alice@kkachi.test", "bob@kkachi.test");
                store.entered.await();

                Thread closer = closeInBackground(f.server());
                // shutdown() gives up waiting for the busy session and closes the socket
                while (!c.isClosedByServer()) {
                    Thread.onSpinWait();
                }
                assertThat(closer.isAlive()).as("close() still waits for the session").isTrue();
                store.release.countDown();
                closer.join();

                assertThat(store.completed.getCount()).as("delivery completed before close() returned").isZero();
                assertThat(store.seen.get().copies()).hasSize(2);
            }
            assertThat(newFiles("alice")).hasSize(1);
            assertThat(newFiles("bob")).hasSize(1);
        });
    }

    /** A connected-looking socket whose writes block until the socket is closed. */
    private static final class StuckSocket extends Socket {
        private final CountDownLatch closedLatch = new CountDownLatch(1);

        @Override
        public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    try {
                        closedLatch.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IOException("socket closed");
                }
            };
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public synchronized void close() {
            closedLatch.countDown();
        }
    }

    @Test
    void shutdownDoesNotHangWhenThe421WriteBlocks() {
        SmtpConfig config = SmtpServerFixture.defaultConfig();
        RecipientPolicy policy = new RecipientPolicy(Set.of("kkachi.test"), a -> true, 100, java.util.List.of());
        SmtpSession session = new SmtpSession(new StuckSocket(), "c1", config, policy,
                d -> List.of(), s -> {});
        assertTimeoutPreemptively(Duration.ofSeconds(5), session::shutdown);
    }

    /** A listener whose first accept() fails, as with "too many open files". */
    private static final class FlakyServerSocket extends ServerSocket {
        private boolean failed;

        FlakyServerSocket() throws IOException {
            super(0, 50, InetAddress.getLoopbackAddress());
        }

        @Override
        public Socket accept() throws IOException {
            if (!failed) {
                failed = true;
                throw new IOException("Too many open files");
            }
            return super.accept();
        }
    }

    @Test
    void acceptLoopSurvivesAnAcceptError() {
        assertTimeoutPreemptively(LIMIT, () -> {
            SmtpConfig config = SmtpServerFixture.defaultConfig();
            RecipientPolicy policy = new RecipientPolicy(Set.of("kkachi.test"), a -> true, 100, java.util.List.of());
            List<String> warnings = new CopyOnWriteArrayList<>();
            Handler capture = new Handler() {
                @Override
                public void publish(LogRecord r) {
                    warnings.add(r.getMessage());
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };
            Logger smtpd = Logger.getLogger("smtpd");
            smtpd.addHandler(capture);
            try (SmtpServer server = new SmtpServer(config, policy, d -> List.of())) {
                server.start(new FlakyServerSocket());
                try (SmtpTestClient c = SmtpTestClient.connect(server.port())) {
                    assertThat(c.readReply()).startsWith("220 ");
                }
            } finally {
                smtpd.removeHandler(capture);
            }
            // maillog prints the logger name glued to the message: "smtpd: accept failed ..."
            assertThat(warnings).anySatisfy(m -> assertThat(m).startsWith(": accept failed"));
        });
    }
}
