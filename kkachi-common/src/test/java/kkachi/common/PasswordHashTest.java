package kkachi.common;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordHashTest {

    @Test
    void deriveMatchesKnownVector() {
        // PBKDF2-HMAC-SHA256("password", "salt", 1, 32)
        assertThat(HexFormat.of().formatHex(PasswordHash.derive("password".toCharArray(), "salt".getBytes(US_ASCII), 1)))
                .isEqualTo("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b");
    }

    @Test
    void createThenParseMatches() {
        String line = PasswordHash.create("s3cret pass".toCharArray());
        assertThat(line).matches("\\{PBKDF2-SHA256\\}600000\\$[A-Za-z0-9+/]{22}\\$[A-Za-z0-9+/]{43}");
        assertThat(PasswordHash.parse(line).matches("s3cret pass".toCharArray())).isTrue();
        assertThat(PasswordHash.parse(line).matches("s3cret Pass".toCharArray())).isFalse();
    }

    @Test
    void saltDiffersEveryTime() {
        assertThat(PasswordHash.create("x".toCharArray())).isNotEqualTo(PasswordHash.create("x".toCharArray()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "secret",
        "{PLAIN}secret",
        "{PBKDF2-SHA256}999$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
        "{PBKDF2-SHA256}10000001$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
        "{PBKDF2-SHA256}600000$AAAA$AAAA",
        "{PBKDF2-SHA256}abc$x$y"
    })
    void rejectsMalformed(String field) {
        assertThatThrownBy(() -> PasswordHash.parse(field))
                .isInstanceOf(IllegalArgumentException.class)
                .message().doesNotContain(field);
    }
}
