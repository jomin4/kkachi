package kkachi.pop3;

import java.net.InetAddress;
import java.time.Duration;

/**
 * Settings of the POP3 listener.
 *
 * @param bindAddress address to listen on
 * @param port TCP port; 0 picks a free port
 * @param timeout idle time after which a session is logged out (RFC 1939 §3)
 * @param authFailureDelay pause before every failed-login reply
 * @param maxAuthFailures failed logins after which the connection is closed
 */
public record Pop3Config(
        InetAddress bindAddress,
        int port,
        Duration timeout,
        Duration authFailureDelay,
        int maxAuthFailures) {}
