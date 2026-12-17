package kkachi.smtp;

import java.net.InetAddress;
import java.time.Duration;

/**
 * Settings of the SMTP listener.
 *
 * @param hostname name announced in the greeting and EHLO reply
 * @param bindAddress address to listen on
 * @param port TCP port; 0 picks a free port
 * @param messageSizeLimit largest accepted message in bytes (advertised as SIZE)
 * @param timeout idle time after which a session is closed
 * @param defaultDomain first mydestination domain, used for a bare {@code postmaster}
 */
public record SmtpConfig(
        String hostname,
        InetAddress bindAddress,
        int port,
        long messageSizeLimit,
        Duration timeout,
        String defaultDomain) {}
