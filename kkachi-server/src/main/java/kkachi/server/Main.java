package kkachi.server;

import java.io.ByteArrayOutputStream;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.net.BindException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.logging.Logger;
import kkachi.common.ConfigException;
import kkachi.common.PasswordHash;

/** Command line entry point: {@code kkachi-server.jar [--config path]} or {@code kkachi-server.jar pw}. */
public final class Main {

    private static final String DEFAULT_CONFIG = "config/kkachi.conf";
    private static final Logger LOG = Logger.getLogger("kkachi");

    private Main() {}

    public static void main(String[] args) throws InterruptedException {
        if (args.length == 1 && args[0].equals("pw")) {
            System.exit(pw(System.console(), System.in, System.out, System.err));
            return;
        }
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
            System.err.println("usage: kkachi-server [--config <path>] | pw  (default config: " + DEFAULT_CONFIG + ")");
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

    /**
     * Prints a PBKDF2 password hash for the users file (spec 6.4).
     * Returns the process exit code: 0 on success, 1 for an empty, mismatching or non-ASCII password.
     */
    static int pw(Console console, InputStream in, PrintStream out, PrintStream err) {
        char[] password;
        if (console != null && console.isTerminal()) {
            password = console.readPassword("Password: ");
            char[] repeat = console.readPassword("Repeat password: ");
            if (password == null || repeat == null || !Arrays.equals(password, repeat)) {
                err.println("passwords do not match");
                return 1;
            }
        } else {
            password = readLine(in);
        }
        if (password == null || password.length == 0) {
            err.println("empty password");
            return 1;
        }
        // The POP3/SMTP command reader decodes US-ASCII, so other characters could never log in.
        for (char c : password) {
            if (c < 0x20 || c > 0x7E) {
                err.println("password must be printable ASCII (0x20-0x7E)");
                return 1;
            }
        }
        out.println(PasswordHash.create(password));
        return 0;
    }

    /** Reads one UTF-8 line without its line ending, or null at end of input. */
    private static char[] readLine(InputStream in) {
        try {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != -1 && b != '\n') {
                line.write(b);
            }
            if (b == -1 && line.size() == 0) {
                return null;
            }
            String text = line.toString(StandardCharsets.UTF_8);
            return (text.endsWith("\r") ? text.substring(0, text.length() - 1) : text).toCharArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static Kkachi fail(String message) {
        LOG.severe(() -> ": " + message);
        System.exit(1);
        return null;
    }
}
