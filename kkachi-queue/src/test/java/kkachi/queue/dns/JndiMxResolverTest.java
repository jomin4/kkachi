package kkachi.queue.dns;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Random;
import javax.naming.CommunicationException;
import javax.naming.NameNotFoundException;
import org.junit.jupiter.api.Test;

class JndiMxResolverTest {

    private static JndiMxResolver resolverWith(DnsLookup lookup) {
        return new JndiMxResolver(25, lookup, new Random(42));
    }

    private static List<String> names(MxResult result) {
        return ((MxResult.Hosts) result).hosts().stream().map(MxHost::name).toList();
    }

    @Test
    void sortsByPreference() throws Exception {
        var resolver = resolverWith((n, t) -> List.of("20 mx2.b.test.", "10 mx1.b.test."));
        MxResult result = resolver.resolve("b.test");
        assertThat(names(result)).containsExactly("mx1.b.test", "mx2.b.test");
        assertThat(((MxResult.Hosts) result).hosts()).allMatch(h -> h.port() == 25);
    }

    @Test
    void implicitMxWhenNoRecords() throws Exception {
        var resolver = resolverWith((n, t) -> List.of());
        assertThat(resolver.resolve("B.test.")).isEqualTo(new MxResult.Hosts(List.of(new MxHost("b.test", 25))));
    }

    @Test
    void nullMx() throws Exception {
        assertThat(resolverWith((n, t) -> List.of("0 .")).resolve("b.test")).isInstanceOf(MxResult.NullMx.class);
    }

    @Test
    void nullMxAmongOthersIsIgnored() throws Exception {
        var resolver = resolverWith((n, t) -> List.of("0 .", "10 mx.b.test."));
        assertThat(names(resolver.resolve("b.test"))).containsExactly("mx.b.test");
    }

    @Test
    void malformedRecordsAreSkipped() throws Exception {
        var resolver = resolverWith((n, t) -> List.of("garbage", "10 mx.b.test."));
        assertThat(names(resolver.resolve("b.test"))).containsExactly("mx.b.test");
        var allBad = resolverWith((n, t) -> List.of("garbage"));
        assertThat(names(allBad.resolve("b.test"))).containsExactly("b.test");
    }

    @Test
    void nxdomain() throws Exception {
        var resolver = resolverWith((n, t) -> {
            throw new NameNotFoundException("nx");
        });
        assertThat(resolver.resolve("x.test")).isInstanceOf(MxResult.NoSuchDomain.class);
    }

    @Test
    void temporaryFailure() throws Exception {
        var resolver = resolverWith((n, t) -> {
            throw new CommunicationException("timeout");
        });
        assertThat(resolver.resolve("x.test")).isInstanceOf(MxResult.TempFailure.class);
    }

    @Test
    void samePreferenceKeepsAllHosts() throws Exception {
        var resolver = resolverWith((n, t) -> List.of("10 a.b.test.", "10 b.b.test.", "10 c.b.test."));
        assertThat(names(resolver.resolve("b.test"))).containsExactlyInAnyOrder("a.b.test", "b.b.test", "c.b.test");
    }
}
