package kkachi.store;

import java.nio.file.Path;

/** One message in a mailbox snapshot: UIDL name, size for LIST/STAT, and its file. */
public record MailboxMessage(String uidl, long size, Path path) {}
