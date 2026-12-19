package kkachi.queue.dns;

import java.util.List;

/** Outcome of an MX lookup (RFC 5321 §5.1, RFC 7505). */
public sealed interface MxResult {

    /** Hosts to try, in order. */
    record Hosts(List<MxHost> hosts) implements MxResult {
        public Hosts {
            hosts = List.copyOf(hosts);
        }
    }

    /** The domain publishes a Null MX: it accepts no mail (RFC 7505 §3). */
    record NullMx() implements MxResult {}

    /** The domain does not exist (NXDOMAIN). */
    record NoSuchDomain() implements MxResult {}

    /** Temporary DNS failure; try again later. */
    record TempFailure(String reason) implements MxResult {}
}
