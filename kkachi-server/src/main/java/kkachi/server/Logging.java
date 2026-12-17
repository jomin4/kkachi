package kkachi.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Routes all logging to stderr (and optionally a file) in maillog format (spec 9). */
final class Logging {

    private Logging() {}

    /** Safe to call more than once: existing root handlers are removed each time. */
    static void configure(Optional<Path> logFile) throws IOException {
        Logger root = Logger.getLogger("");
        for (Handler h : root.getHandlers()) {
            root.removeHandler(h);
            h.close();
        }
        root.setLevel(Level.INFO);
        ConsoleHandler console = new ConsoleHandler(); // writes to System.err
        console.setLevel(Level.ALL);
        console.setFormatter(new MaillogFormatter());
        root.addHandler(console);
        if (logFile.isPresent()) {
            Path file = logFile.get();
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            FileHandler handler = new FileHandler(file.toString(), true);
            handler.setLevel(Level.ALL);
            handler.setFormatter(new MaillogFormatter());
            root.addHandler(handler);
        }
    }
}
