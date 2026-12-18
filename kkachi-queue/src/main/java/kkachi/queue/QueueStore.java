package kkachi.queue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Folder-based mail queue (spec section 8.1): one body file in {@code body/} and one envelope file
 * that moves between {@code incoming/}, {@code active/} and {@code deferred/}. A message is "in the
 * queue" exactly when its envelope is in one of those three folders.
 *
 * <p>Directory fsync is not done (Windows cannot); file contents are always fsynced.
 */
public final class QueueStore {

    private static final Logger LOG = Logger.getLogger("qmgr");
    /** Queue ids become file names, so only these characters are ever allowed (path traversal guard). */
    private static final Pattern VALID_ID = Pattern.compile("[0-9A-Za-z]+");
    private static final String ENV = ".env";
    private static final String MSG = ".msg";

    private final Path tmp;
    private final Path body;
    private final Path root;

    public QueueStore(Path queueDirectory) {
        this.root = queueDirectory;
        this.tmp = queueDirectory.resolve("tmp");
        this.body = queueDirectory.resolve("body");
    }

    /** A message written in {@code tmp/} that may be made visible with {@link #commit()}. */
    public interface Prepared {
        void commit() throws IOException;

        /** Deletes the temporary files; never throws (failures are logged). */
        void rollback();
    }

    private Path folder(QueueFolder f) {
        return root.resolve(f.dirName());
    }

    private void ensureDirs() throws IOException {
        Files.createDirectories(tmp);
        Files.createDirectories(body);
        for (QueueFolder f : QueueFolder.values()) {
            Files.createDirectories(folder(f));
        }
    }

    private static String checkId(String id) {
        if (id == null || !VALID_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid queue id");
        }
        return id;
    }

    /** Spec 8.6: clean tmp/, return active/ envelopes to incoming/, drop bodies without an envelope. */
    public RecoveryReport recover() throws IOException {
        ensureDirs();
        int tmpRemoved = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(tmp)) {
            for (Path p : ds) {
                Files.deleteIfExists(p);
                tmpRemoved++;
            }
        }
        int recovered = 0;
        List<String> active = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(folder(QueueFolder.ACTIVE), "*" + ENV)) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                active.add(name.substring(0, name.length() - ENV.length()));
            }
        }
        for (String id : active) {
            if (!VALID_ID.matcher(id).matches()) {
                LOG.warning(": skipping active envelope with invalid file name");
                continue;
            }
            move(id, QueueFolder.ACTIVE, QueueFolder.INCOMING);
            recovered++;
        }
        int orphans = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(body)) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                String id = name.endsWith(MSG) ? name.substring(0, name.length() - MSG.length()) : name;
                if (!hasEnvelope(id)) {
                    Files.deleteIfExists(p);
                    orphans++;
                }
            }
        }
        if (recovered + tmpRemoved + orphans > 0) {
            LOG.fine(": recovery: " + recovered + " requeued, " + tmpRemoved + " tmp files and "
                    + orphans + " orphan bodies removed");
        }
        return new RecoveryReport(recovered, tmpRemoved, orphans);
    }

    private boolean hasEnvelope(String id) {
        for (QueueFolder f : QueueFolder.values()) {
            if (Files.exists(folder(f).resolve(id + ENV))) {
                return true;
            }
        }
        return false;
    }

    /** Spec 8.2 step 1: write body and envelope into tmp/ and fsync them. */
    public Prepared prepare(Envelope envelope, byte[] message) throws IOException {
        String id = checkId(envelope.queueId());
        ensureDirs();
        // Never touch files of an existing message: refuse before creating anything.
        if (Files.exists(body.resolve(id + MSG)) || hasEnvelope(id)) {
            throw new FileAlreadyExistsException(id);
        }
        Path tmpBody = tmp.resolve(id + MSG);
        Path tmpEnv = tmp.resolve(id + ENV);
        writeNew(tmpBody, message); // CREATE_NEW: throws, deleting nothing, if another prepare owns the id
        try {
            writeNew(tmpEnv, EnvelopeCodec.write(envelope));
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tmpBody); // ours: tmpBody was created just above
            if (!(e instanceof FileAlreadyExistsException)) {
                deleteQuietly(tmpEnv);
            }
            throw e;
        }
        return new PreparedImpl(id, tmpBody, tmpEnv);
    }

    private final class PreparedImpl implements Prepared {
        private final String id;
        private final Path tmpBody;
        private final Path tmpEnv;
        private boolean done;

        PreparedImpl(String id, Path tmpBody, Path tmpEnv) {
            this.id = id;
            this.tmpBody = tmpBody;
            this.tmpEnv = tmpEnv;
        }

        @Override
        public synchronized void commit() throws IOException {
            if (done) {
                throw new IllegalStateException("already committed or rolled back");
            }
            Path finalBody = body.resolve(id + MSG);
            // ATOMIC_MOVE may replace an existing target, so check first (spec 8.2 step 2).
            if (Files.exists(finalBody)) {
                throw new FileAlreadyExistsException(finalBody.toString());
            }
            Files.move(tmpBody, finalBody, StandardCopyOption.ATOMIC_MOVE);
            try {
                // Spec 8.2 step 3: the envelope moves last; this is the moment it enters the queue.
                Files.move(tmpEnv, folder(QueueFolder.INCOMING).resolve(id + ENV), StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) {
                try {
                    Files.move(finalBody, tmpBody, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException | RuntimeException back) {
                    e.addSuppressed(back);
                    deleteQuietly(finalBody); // an orphan body would be cleaned by recover() anyway
                }
                throw e;
            }
            done = true;
        }

        @Override
        public synchronized void rollback() {
            if (done) {
                return;
            }
            done = true;
            deleteQuietly(tmpBody);
            deleteQuietly(tmpEnv);
        }
    }

    /** Envelopes in {@code folder}, oldest arrival first. Unreadable ones are skipped (spec 8.3). */
    public List<Envelope> list(QueueFolder folder) throws IOException {
        ensureDirs();
        List<Envelope> result = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(folder(folder), "*" + ENV)) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                String id = name.substring(0, name.length() - ENV.length());
                if (!VALID_ID.matcher(id).matches()) {
                    LOG.warning(": skipping envelope with invalid file name in " + folder.dirName());
                    continue;
                }
                try {
                    Envelope e = EnvelopeCodec.read(Files.readAllBytes(p));
                    if (!e.queueId().equals(id)) {
                        LOG.warning(": skipping envelope " + id + ": id does not match file name");
                        continue;
                    }
                    result.add(e);
                } catch (EnvelopeFormatException | IOException e) {
                    LOG.warning(": skipping unreadable envelope " + id + " in " + folder.dirName() + ": "
                            + e.getMessage());
                }
            }
        }
        result.sort(Comparator.comparing(Envelope::arrival).thenComparing(Envelope::queueId));
        return result;
    }

    /** Changes a message's state with one atomic rename of its envelope (spec 8.1). */
    public void move(String queueId, QueueFolder from, QueueFolder to) throws IOException {
        String id = checkId(queueId);
        Files.move(folder(from).resolve(id + ENV), folder(to).resolve(id + ENV), StandardCopyOption.ATOMIC_MOVE);
    }

    /** Rewrites an envelope in place: write tmp, fsync, atomic replace (spec 8.3). */
    public void update(Envelope envelope, QueueFolder folder) throws IOException {
        String id = checkId(envelope.queueId());
        ensureDirs();
        Path tmpFile = tmp.resolve(id + ".upd");
        try {
            try (FileChannel ch = FileChannel.open(tmpFile, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                writeFully(ch, EnvelopeCodec.write(envelope));
                ch.force(true);
            }
            Files.move(tmpFile, folder(folder).resolve(id + ENV), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tmpFile);
            throw e;
        }
    }

    public byte[] readBody(String queueId) throws IOException {
        return Files.readAllBytes(body.resolve(checkId(queueId) + MSG));
    }

    /** Removes a finished message: envelope first, so a crash never leaves a queued message without body. */
    public void delete(String queueId, QueueFolder folder) throws IOException {
        String id = checkId(queueId);
        Files.deleteIfExists(folder(folder).resolve(id + ENV));
        Files.deleteIfExists(body.resolve(id + MSG));
    }

    private static void writeNew(Path file, byte[] bytes) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            writeFully(ch, bytes);
            ch.force(true);
        }
    }

    private static void writeFully(FileChannel ch, byte[] bytes) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        while (buf.hasRemaining()) {
            ch.write(buf);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException e) {
            LOG.warning(": could not delete " + file.getFileName() + ": " + e.getMessage());
        }
    }
}
