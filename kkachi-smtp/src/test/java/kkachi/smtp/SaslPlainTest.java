package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** RFC 4616 §2 PLAIN message parsing. */
class SaslPlainTest {

    private static Optional<SaslPlain> parse(String message) {
        return SaslPlain.parse(message.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesThreeParts() {
        SaslPlain p = parse("\0alice@kkachi.test\0alice-pw").orElseThrow();
        assertThat(p.authzid()).isEmpty();
        assertThat(p.authcid()).isEqualTo("alice@kkachi.test");
        assertThat(p.password()).containsExactly("alice-pw".toCharArray());
    }

    @Test
    void keepsAuthzid() {
        SaslPlain p = parse("alice@kkachi.test\0alice@kkachi.test\0pw").orElseThrow();
        assertThat(p.authzid()).isEqualTo("alice@kkachi.test");
        assertThat(p.authcid()).isEqualTo("alice@kkachi.test");
    }

    @Test
    void decodesUtf8Password() {
        SaslPlain p = parse("\0hangul@kkachi.test\0비밀번호").orElseThrow();
        assertThat(p.password()).containsExactly("비밀번호".toCharArray());
    }

    @Test
    void rejectsWrongNulCount() {
        assertThat(parse("alice\0pw")).isEmpty();
        assertThat(parse("a\0b\0c\0d")).isEmpty();
        assertThat(parse("")).isEmpty();
    }

    @Test
    void rejectsEmptyAuthcidOrPassword() {
        assertThat(parse("\0\0pw")).isEmpty();
        assertThat(parse("\0alice@kkachi.test\0")).isEmpty();
    }

    @Test
    void rejectsMalformedUtf8() {
        byte[] bad = {0, 'a', 0, (byte) 0xC3};
        assertThat(SaslPlain.parse(bad)).isEmpty();
    }

    @Test
    void toStringHidesPassword() {
        SaslPlain p = parse("\0alice@kkachi.test\0alice-pw").orElseThrow();
        assertThat(p.toString()).doesNotContain("alice-pw");
    }
}
