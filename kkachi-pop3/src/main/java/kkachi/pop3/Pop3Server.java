package kkachi.pop3;

import java.io.IOException;
import java.util.logging.Logger;
import kkachi.common.Authenticator;
import kkachi.common.net.TcpServer;
import kkachi.store.MailboxStore;

/** Listens for POP3 connections and runs one {@link Pop3Session} per connection (spec 8.1). */
public final class Pop3Server implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("pop3d");

    private final Pop3Config config;
    private final TcpServer tcp;

    public Pop3Server(Pop3Config config, Authenticator authenticator, MailboxStore store) {
        this.config = config;
        this.tcp = new TcpServer("pop3", "p", LOG,
                (socket, id, onFinished) ->
                        new Pop3Session(socket, id, config, authenticator, store, onFinished));
    }

    /** Binds the listener and runs the accept loop on a virtual thread; returns at once. */
    public void start() throws IOException {
        tcp.start(config.bindAddress(), config.port());
    }

    /** The port actually bound (useful when configured as 0). */
    public int port() {
        return tcp.port();
    }

    /**
     * Stops listening, then tells every open session {@code -ERR [SYS/TEMP]} and closes it.
     * Safe to call more than once.
     */
    @Override
    public void close() {
        tcp.close();
    }
}
