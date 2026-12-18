package kkachi.queue.dns;

/** Finds the mail exchangers for a domain. */
public interface MxResolver {
    MxResult resolve(String domain) throws InterruptedException;
}
