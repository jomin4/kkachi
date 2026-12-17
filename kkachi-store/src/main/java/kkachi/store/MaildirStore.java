package kkachi.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;
import kkachi.common.MailAddress;

/**
 * Maildir storage with two-phase delivery (spec section 7.2): every copy is first written and
 * fsynced in {@code tmp/}; only when all succeeded are they moved into {@code new/}.
 */
public final class MaildirStore implements MailStore {

    private static final Logger LOG = Logger.getLogger("local");
    private static final int MAX_NAME_ATTEMPTS = 5;
    /** Windows cannot open a directory as a FileChannel, so directory fsync is skipped there (spec 7.2). */
    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private final Path mailRoot;
    private final MaildirNames names;
    private final DirectorySync sync;

    public MaildirStore(Path mailRoot, String hostname) {
        this(mailRoot, new MaildirNames(Clock.systemUTC(), ProcessHandle.current().pid(), hostname));
    }

    MaildirStore(Path mailRoot, MaildirNames names) {
        this(mailRoot, names, MaildirStore::fsyncDirectory);
    }

    /** Test seam: {@code sync} replaces the directory fsync. */
    MaildirStore(Path mailRoot, MaildirNames names, DirectorySync sync) {
        this.mailRoot = mailRoot;
        this.names = names;
        this.sync = sync;
    }

    /** Makes a directory's entries (renames, new subdirectories) durable. */
    @FunctionalInterface
    interface DirectorySync {
        void sync(Path dir) throws IOException;
    }

    /** A copy that is written in tmp/ and may later be moved to new/. */
    private static final class Prepared {
        final MailAddress recipient;
        final Path newDir;
        final long size;
        Path tmpFile;
        Path finalFile;

        Prepared(MailAddress recipient, Path newDir, long size) {
            this.recipient = recipient;
            this.newDir = newDir;
            this.size = size;
        }
    }

    @Override
    public List<Path> deliver(Delivery delivery) throws MailStoreException {
        List<Prepared> prepared = new ArrayList<>();
        try {
            // Phase 1 (spec 7.2.1): write and fsync every copy in tmp/.
            for (RecipientCopy copy : delivery.copies()) {
                prepare(delivery, copy, prepared);
            }
            // Phase 2 (spec 7.2.2): only now make the copies visible in new/.
            Set<Path> newDirs = new LinkedHashSet<>();
            for (Prepared p : prepared) {
                commit(p);
                newDirs.add(p.newDir);
            }
            for (Path dir : newDirs) {
                sync.sync(dir); // spec 7.2.2: the rename must survive a power loss too
            }
        } catch (IOException | RuntimeException e) {
            MailStoreException failure = new MailStoreException("could not store message: " + e.getMessage(), e);
            cleanup(prepared, failure);
            throw failure;
        }

        List<Path> result = new ArrayList<>();
        for (Prepared p : prepared) {
            result.add(p.finalFile);
            LOG.info("[" + delivery.sessionTag() + "] delivered <" + p.recipient.key() + "> to "
                    + mailRoot.relativize(p.finalFile).toString().replace('\\', '/'));
        }
        return result;
    }

    private void prepare(Delivery delivery, RecipientCopy copy, List<Prepared> prepared) throws IOException {
        MailAddress rcpt = copy.recipient();
        Path domainDir = mailRoot.resolve(rcpt.domain().toLowerCase(Locale.ROOT));
        Path userDir = domainDir.resolve(rcpt.localPart().toLowerCase(Locale.ROOT));
        Path tmpDir = userDir.resolve("tmp");
        Path newDir = userDir.resolve("new");
        Files.createDirectories(mailRoot);
        for (Path dir : List.of(domainDir, userDir, tmpDir, newDir, userDir.resolve("cur"))) {
            ensureDirectory(dir);
        }

        // spec 7.4: Return-Path line + trace headers + message, nothing else touched.
        byte[] returnPath = ("Return-Path: <" + delivery.reversePath() + ">\r\n")
                .getBytes(StandardCharsets.UTF_8);
        long size = (long) returnPath.length + copy.traceHeaders().length + delivery.message().length;
        Prepared p = new Prepared(rcpt, newDir, size);
        prepared.add(p); // registered first so a failed write is still cleaned up

        for (int attempt = 1; ; attempt++) {
            Path tmpFile = tmpDir.resolve(names.next(size));
            try (FileChannel ch = FileChannel.open(tmpFile, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                p.tmpFile = tmpFile;
                writeFully(ch, returnPath);
                writeFully(ch, copy.traceHeaders());
                writeFully(ch, delivery.message());
                ch.force(true);
                return;
            } catch (FileAlreadyExistsException e) {
                p.tmpFile = null; // not ours, must not be deleted
                if (attempt >= MAX_NAME_ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    private void commit(Prepared p) throws IOException {
        String name = p.tmpFile.getFileName().toString();
        for (int attempt = 1; ; attempt++) {
            Path target = p.newDir.resolve(name);
            // ATOMIC_MOVE silently replaces an existing target, so check first to never overwrite a message.
            if (!Files.exists(target)) {
                Files.move(p.tmpFile, target, StandardCopyOption.ATOMIC_MOVE);
                p.tmpFile = null;
                p.finalFile = target;
                return;
            }
            if (attempt >= MAX_NAME_ATTEMPTS) {
                throw new FileAlreadyExistsException(target.toString());
            }
            name = names.next(p.size);
        }
    }

    private static void writeFully(FileChannel ch, byte[] bytes) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        while (buf.hasRemaining()) {
            ch.write(buf);
        }
    }

    /** Creates {@code dir} if missing and then makes its entry in the parent durable. */
    private void ensureDirectory(Path dir) throws IOException {
        if (Files.isDirectory(dir)) {
            return;
        }
        try {
            Files.createDirectory(dir);
        } catch (FileAlreadyExistsException e) {
            if (!Files.isDirectory(dir)) {
                throw e; // a plain file is in the way
            }
            return; // another session created it at the same moment
        }
        sync.sync(dir.getParent());
    }

    /** fsync of a directory; errors fail the delivery, except on Windows where it is skipped. */
    private static void fsyncDirectory(Path dir) throws IOException {
        if (WINDOWS) {
            return;
        }
        try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
            ch.force(true);
        }
    }

    /** Removes every copy made so far; cleanup problems are attached to {@code failure}, never thrown. */
    private static void cleanup(List<Prepared> prepared, MailStoreException failure) {
        for (Prepared p : prepared) {
            deleteQuietly(p.finalFile, failure);
            deleteQuietly(p.tmpFile, failure);
        }
    }

    private static void deleteQuietly(Path file, MailStoreException failure) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
        }
    }
}
