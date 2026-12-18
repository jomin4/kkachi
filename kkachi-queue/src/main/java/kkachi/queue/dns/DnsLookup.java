package kkachi.queue.dns;

import java.util.List;
import javax.naming.NamingException;

/** Raw DNS record lookup. Returns record value strings, e.g. {@code "10 mx.b.test."}; empty when none. */
public interface DnsLookup {
    List<String> lookup(String name, String type) throws NamingException;
}
