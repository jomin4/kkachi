package kkachi.queue.dns;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.random.RandomGenerator;
import java.util.logging.Logger;
import javax.naming.NameNotFoundException;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;

/** MX lookup through the JDK's built-in JNDI DNS provider (no extra dependency). */
public final class JndiMxResolver implements MxResolver {

    private static final Logger LOG = Logger.getLogger("dns");

    private final int port;
    private final DnsLookup lookup;
    private final RandomGenerator random;

    /** Uses the operating system's DNS configuration. */
    public JndiMxResolver(int port) {
        this(port, jndiLookup(), RandomGenerator.getDefault());
    }

    JndiMxResolver(int port, DnsLookup lookup, RandomGenerator random) {
        this.port = port;
        this.lookup = lookup;
        this.random = random;
    }

    @Override
    public MxResult resolve(String domain) throws InterruptedException {
        String name = normalize(domain);
        List<String> records;
        try {
            records = lookup.lookup(name, "MX");
        } catch (NameNotFoundException e) {
            return new MxResult.NoSuchDomain();
        } catch (NamingException e) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            return new MxResult.TempFailure(String.valueOf(e.getMessage()));
        }

        // preference -> hosts (RFC 5321 §5.1: lowest preference first)
        var byPreference = new TreeMap<Integer, List<MxHost>>();
        boolean sawNull = false;
        int valid = 0;
        for (String record : records) {
            String[] parts = record.trim().split("\\s+");
            int preference;
            try {
                if (parts.length != 2) {
                    throw new NumberFormatException();
                }
                preference = Integer.parseInt(parts[0]);
            } catch (NumberFormatException e) {
                LOG.fine(": skipping malformed MX record for " + name);
                continue;
            }
            valid++;
            String host = normalize(parts[1]);
            if (host.isEmpty()) {
                sawNull = true; // "." is the root, i.e. empty after stripping
                continue;
            }
            byPreference.computeIfAbsent(preference, k -> new ArrayList<>()).add(new MxHost(host, port));
        }

        // RFC 7505 §3: exactly one record, with host "."
        if (sawNull && valid == 1) {
            return new MxResult.NullMx();
        }
        if (byPreference.isEmpty()) {
            // RFC 5321 §5.1: no MX -> the domain itself is the implicit MX
            return new MxResult.Hosts(List.of(new MxHost(name, port)));
        }
        var result = new ArrayList<MxHost>();
        for (List<MxHost> group : byPreference.values()) {
            // equal preference: random order spreads the load
            Collections.shuffle(group, random);
            result.addAll(group);
        }
        return new MxResult.Hosts(result);
    }

    private static String normalize(String domain) {
        String d = domain.toLowerCase(Locale.ROOT);
        return d.endsWith(".") ? d.substring(0, d.length() - 1) : d;
    }

    private static DnsLookup jndiLookup() {
        return (name, type) -> {
            var env = new Hashtable<String, String>();
            env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
            env.put("com.sun.jndi.dns.timeout.initial", "2000");
            env.put("com.sun.jndi.dns.timeout.retries", "2");
            DirContext ctx = new InitialDirContext(env);
            try {
                Attributes attrs = ctx.getAttributes(name, new String[] {type});
                Attribute attr = attrs.get(type);
                var values = new ArrayList<String>();
                if (attr != null) {
                    NamingEnumeration<?> e = attr.getAll();
                    while (e.hasMore()) {
                        values.add(String.valueOf(e.next()));
                    }
                }
                return values;
            } finally {
                ctx.close();
            }
        };
    }

}
