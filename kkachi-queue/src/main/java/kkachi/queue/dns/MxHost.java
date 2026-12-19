package kkachi.queue.dns;

/** One host to try for a domain; the SMTP client connects to it by name. */
public record MxHost(String name, int port) {}
