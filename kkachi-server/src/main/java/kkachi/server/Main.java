package kkachi.server;

import java.io.IOException;
import java.net.BindException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.logging.Logger;
import kkachi.common.ConfigException;

/** Command line entry point: {@code kkachi-server.jar [--config path]}. */
public final class Main {

    private static final String DEFAULT_CONFIG = "config/kkachi.conf";
    private static final Logger LOG = Logger.getLogger("kkachi");

    private Main() {}

    public static void main(String[] args) throws InterruptedException {
        Kkachi server = run(args);
        if (server == null) {
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "kkachi-shutdown"));
        server.awaitClose();
    }

    /** Starts the server, or exits the process with 2 (usage) or 1 (startup failure). */
    private static Kkachi run(String[] args) {
        Path configPath;
        if (args.length == 0) {
            configPath = Path.of(DEFAULT_CONFIG);
        } else if (args.length == 2 && args[0].equals("--config")) {
            configPath = Path.of(args[1]);
        } else {
            System.err.println("usage: kkachi-server [--config <path>]  (default: " + DEFAULT_CONFIG + ")");
            System.exit(2);
            return null;
        }
        try {
            Logging.configure(Optional.empty());
            KkachiConfig config = KkachiConfig.load(configPath);
            Logging.configure(config.logFile());
            return Kkachi.start(config);
        } catch (ConfigException e) {
            return fail(e.getMessage());
        } catch (BindException e) {
            return fail("cannot bind: " + e.getMessage());
        } catch (IOException e) {
            return fail(e.toString());
        }
    }

    private static Kkachi fail(String message) {
        LOG.severe(() -> ": " + message);
        System.exit(1);
        return null;
    }
}
