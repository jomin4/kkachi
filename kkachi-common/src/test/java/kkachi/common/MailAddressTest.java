package kkachi.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MailAddressTest {

    @Test
    void parsesSimpleAddress() throws AddressSyntaxException {
        var a = MailAddress.parse("Alice@Kkachi.TEST");
        assertThat(a.localPart()).isEqualTo("Alice");
        assertThat(a.domain()).isEqualTo("Kkachi.TEST");
        assertThat(a.key()).isEqualTo("alice@kkachi.test");
        assertThat(a).hasToString("Alice@Kkachi.TEST");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "alice", "@kkachi.test", "alice@", "a..b@kkachi.test",
            ".a@kkachi.test", "a.@kkachi.test", "\"a b\"@kkachi.test", "alice@[127.0.0.1]",
            "alice@-bad.test", "alice@bad-.test", "alice@a..test", "a b@kkachi.test",
            "a@b@kkachi.test"})
    void rejectsBadSyntax(String s) {
        assertThatThrownBy(() -> MailAddress.parse(s)).isInstanceOf(AddressSyntaxException.class);
    }

    @Test
    void acceptsPercentAndBangInLocalPart() throws AddressSyntaxException {
        assertThat(MailAddress.parse("a%b@kkachi.test").localPart()).isEqualTo("a%b");
        assertThat(MailAddress.parse("a!b@kkachi.test").localPart()).isEqualTo("a!b");
    }

    @Test
    void localPartLimitIs64() throws AddressSyntaxException {
        assertThat(MailAddress.parse("a".repeat(64) + "@kkachi.test").localPart()).hasSize(64);
        assertThatThrownBy(() -> MailAddress.parse("a".repeat(65) + "@kkachi.test"))
                .isInstanceOf(AddressSyntaxException.class);
    }

    @Test
    void domainLimitIs255() throws AddressSyntaxException {
        String label = "a".repeat(60);
        String ok = String.join(".", label, label, label, label, "a".repeat(11)); // 255 chars
        assertThat(ok).hasSize(255);
        assertThat(MailAddress.parse("a@" + ok).domain()).hasSize(255);
        assertThatThrownBy(() -> MailAddress.parse("a@" + ok + "b"))
                .isInstanceOf(AddressSyntaxException.class);
    }
}
