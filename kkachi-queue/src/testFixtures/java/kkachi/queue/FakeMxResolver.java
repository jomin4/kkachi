package kkachi.queue;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import kkachi.queue.dns.MxHost;
import kkachi.queue.dns.MxResolver;
import kkachi.queue.dns.MxResult;

/** Test resolver: only ever answers 127.0.0.1, never touches real DNS. */
public final class FakeMxResolver implements MxResolver {

    private final Map<String, MxResult> answers = new ConcurrentHashMap<>();

    public FakeMxResolver route(String domain, int port) {
        answers.put(key(domain), new MxResult.Hosts(List.of(new MxHost("127.0.0.1", port))));
        return this;
    }

    public FakeMxResolver nullMx(String domain) {
        answers.put(key(domain), new MxResult.NullMx());
        return this;
    }

    public FakeMxResolver noSuchDomain(String domain) {
        answers.put(key(domain), new MxResult.NoSuchDomain());
        return this;
    }

    public FakeMxResolver tempFailure(String domain) {
        answers.put(key(domain), new MxResult.TempFailure("fake temporary failure"));
        return this;
    }

    @Override
    public MxResult resolve(String domain) {
        return answers.getOrDefault(key(domain), new MxResult.NoSuchDomain());
    }

    private static String key(String domain) {
        return domain.toLowerCase(Locale.ROOT);
    }
}
