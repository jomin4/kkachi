package kkachi.common.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class CidrTest {

    @Test
    void containsWithinPrefix() {
        Cidr net = Cidr.parse("172.30.0.0/16");
        assertThat(net.contains(InetAddress.ofLiteral("172.30.5.9"))).isTrue();
        assertThat(net.contains(InetAddress.ofLiteral("172.31.0.1"))).isFalse();
    }

    @Test
    void hostDefaultsToFullLength() {
        assertThat(Cidr.parse("127.0.0.1").prefixLength()).isEqualTo(32);
        assertThat(Cidr.parse("::1").prefixLength()).isEqualTo(128);
    }

    @Test
    void ipv6Loopback() {
        assertThat(Cidr.parse("::1/128").contains(InetAddress.ofLiteral("::1"))).isTrue();
    }

    @Test
    void familiesDoNotMix() {
        assertThat(Cidr.parse("127.0.0.1/32").contains(InetAddress.ofLiteral("::1"))).isFalse();
    }

    @Test
    void coversEverything() {
        assertThat(Cidr.parse("0.0.0.0/0").coversEverything()).isTrue();
        assertThat(Cidr.parse("::/0").coversEverything()).isTrue();
        assertThat(Cidr.parse("10.0.0.0/8").coversEverything()).isFalse();
    }

    @Test
    void rejectsBadInput() {
        for (String bad : List.of("", "mail.b.test/24", "10.0.0.0/33", "::1/129", "10.0.0.0/-1", "10.0.0/8")) {
            assertThatThrownBy(() -> Cidr.parse(bad))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(bad);
        }
    }
}
