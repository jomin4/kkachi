package kkachi.common.net;

/** One client connection, as seen by {@link TcpServer}. */
public interface Session extends Runnable {

    /** The connection id, such as {@code c1}. */
    String id();

    /** Tells the client the server is going down and closes the connection. Thread-safe. */
    void shutdown();

    /**
     * Waits until {@link #run()} has ended or {@code deadlineNanos} (a {@link System#nanoTime()}
     * value) has passed.
     */
    void awaitFinished(long deadlineNanos) throws InterruptedException;
}
