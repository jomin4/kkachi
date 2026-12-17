package kkachi.common;

/** Answers whether a mailbox exists for an address. */
public interface UserDirectory {

    /** Returns true if the address (compared by {@link MailAddress#key()}) is a known user. */
    boolean exists(MailAddress address);
}
