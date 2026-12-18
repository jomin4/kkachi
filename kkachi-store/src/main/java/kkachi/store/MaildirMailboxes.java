package kkachi.store;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.stream.Stream;
import kkachi.common.MailAddress;

/**
 * Maildir implementation of {@link MailboxStore} (spec section 7). The lock is in-process only:
 * one process is assumed (spec 7.1.1). Layout matches {@link MaildirStore}.
 */
public final class MaildirMailboxes implements MailboxStore {

    private static final Logger LOG = Logger.getLogger("maildir");

    private final Path mailRoot;
    private final char sep;
    private final Set<String> locked = ConcurrentHashMap.newKeySet();

    public MaildirMailboxes(Path mailRoot, char infoSeparator) {
        this.mailRoot = mailRoot;
        this.sep = infoSeparator;
    }

    /** ';' on Windows (':' is invalid in NTFS names), ':' elsewhere. Same OS test as MaildirStore. */
    public static char defaultInfoSeparator() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        return windows ? ';' : ':';
    }

    @Override
    public Mailbox open(MailAddress user) throws MailboxLockedException, MailStoreException {
        String key = user.key();
        // spec 7.1.1: take the in-process lock first; fail if another session holds it.
        if (!locked.add(key)) {
            throw new MailboxLockedException("mailbox is locked: " + key);
        }
        try {
            Path userDir = mailRoot
                    .resolve(user.domain().toLowerCase(Locale.ROOT))
                    .resolve(user.localPart().toLowerCase(Locale.ROOT));
            // spec 7.1.2: no folder at all means an empty mailbox; nothing is created.
            if (!Files.isDirectory(userDir)) {
                return new OpenMailbox(key, List.of(), 0);
            }
            Path cur = userDir.resolve("cur");
            Path newDir = userDir.resolve("new");
            int moved = moveNewToCur(newDir, cur);
            return new OpenMailbox(key, snapshot(cur, newDir), moved);
        } catch (IOException | RuntimeException e) {
            locked.remove(key);
            throw new MailStoreException("could not open mailbox: " + e.getMessage(), e);
        }
    }

    /** spec 7.1.3: move each new/ file to cur/ with an empty info suffix; failures stay in new/. */
    private int moveNewToCur(Path newDir, Path cur) throws IOException {
        if (!Files.isDirectory(newDir)) {
            return 0;
        }
        int moved = 0;
        for (Path src : listFiles(newDir)) {
            if (!Files.isDirectory(cur)) {
                Files.createDirectories(cur);
            }
            Path dst = cur.resolve(MaildirFileNames.withInfo(src.getFileName().toString(), sep));
            if (Files.exists(dst)) {
                continue; // spec 7.1.3: never overwrite; the new/ file stays and is listed
            }
            try {
                Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE);
                moved++;
            } catch (IOException | UnsupportedOperationException e) {
                // includes AtomicMoveNotSupportedException; spec 7.1.3: warn, keep the new/ path
                LOG.warning("could not move " + src.getFileName() + " to cur/: " + e.getClass().getSimpleName());
            }
        }
        return moved;
    }

    /** spec 7.1.4: list cur/ and the remaining new/ files, ordered by delivery time then name. */
    private List<MailboxMessage> snapshot(Path cur, Path newDir) throws IOException {
        List<Path> files = new ArrayList<>(listFiles(cur));
        files.addAll(listFiles(newDir));
        files.sort(Comparator.comparing(p -> p.getFileName().toString(), MaildirFileNames.deliveryOrder()));
        List<MailboxMessage> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Path p : files) {
            String base = MaildirFileNames.baseName(p.getFileName().toString(), sep);
            // spec 7.2: size from ",S=" in the name, else the real file size
            long size = MaildirFileNames.sizeFromName(base).orElse(-1);
            if (size < 0) {
                size = Files.size(p);
            }
            // RFC 1939 §7: UIDLs must be unique; later duplicates are derived from folder + full file name
            String folder = p.getParent().getFileName().toString();
            String uidl = MaildirFileNames.uniqueUidl(base, folder, p.getFileName().toString(), used);
            result.add(new MailboxMessage(uidl, size, p));
        }
        return List.copyOf(result);
    }

    /** Regular, non-hidden files only (spec 7.1.4); a missing directory is empty. */
    private static List<Path> listFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> !p.getFileName().toString().startsWith("."))
                    .filter(Files::isRegularFile)
                    .toList();
        }
    }

    private final class OpenMailbox implements Mailbox {
        private final String key;
        private final List<MailboxMessage> messages;
        private final int moved;
        private final AtomicBoolean released = new AtomicBoolean();

        OpenMailbox(String key, List<MailboxMessage> messages, int moved) {
            this.key = key;
            this.messages = messages;
            this.moved = moved;
        }

        @Override
        public List<MailboxMessage> messages() {
            return messages;
        }

        @Override
        public int movedToCur() {
            return moved;
        }

        @Override
        public InputStream openContent(MailboxMessage m) throws IOException {
            return Files.newInputStream(m.path());
        }

        @Override
        public int commit(Collection<MailboxMessage> toDelete) {
            int notRemoved = 0;
            try {
                for (MailboxMessage m : toDelete) {
                    try {
                        Files.deleteIfExists(m.path()); // spec 7.3: already gone counts as deleted
                    } catch (IOException e) {
                        notRemoved++; // spec 7.3: keep going with the rest
                        LOG.warning("could not delete " + m.path().getFileName() + ": "
                                + e.getClass().getSimpleName());
                    }
                }
            } finally {
                release(); // spec 7.3: always unlock at the end
            }
            return notRemoved;
        }

        @Override
        public void close() {
            release(); // spec 7.3: closing without commit deletes nothing
        }

        private void release() {
            if (released.compareAndSet(false, true)) {
                locked.remove(key);
            }
        }
    }
}
