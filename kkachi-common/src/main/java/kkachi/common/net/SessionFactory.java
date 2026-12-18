package kkachi.common.net;

import java.net.Socket;
import java.util.function.Consumer;

/** Creates the {@link Session} for one accepted connection. */
@FunctionalInterface
public interface SessionFactory {

    /**
     * @param socket the accepted connection
     * @param id the connection id, unique per server
     * @param onFinished to be called by the session when it ends, so the server can forget it
     */
    Session create(Socket socket, String id, Consumer<Session> onFinished);
}
