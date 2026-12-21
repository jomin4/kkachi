package kkachi.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Collections;
import javax.net.ssl.SSLContext;
import kkachi.common.ConfigException;
import kkachi.smtp.TestTls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TlsContextsTest {

    private static final Secret PASSWORD = Secret.of(TestTls.KEYSTORE_PASSWORD);

    @TempDir Path dir;

    @Test
    void loadsTestKeystore() {
        SSLContext context = TlsContexts.load(TestTls.copyKeystoreTo(dir), PASSWORD);

        assertThat(context.getProtocol()).isEqualTo("TLS");
        assertThat(context.createSSLEngine().getUseClientMode()).isFalse();
    }

    @Test
    void missingFileIsConfigError() {
        Path missing = dir.resolve("data/tls/kkachi.p12");

        assertThatThrownBy(() -> TlsContexts.load(missing, PASSWORD))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_tls_keystore")
                .hasMessageContaining("keytool");
    }

    @Test
    void wrongPasswordIsConfigError() {
        Path keystore = TestTls.copyKeystoreTo(dir);
        String wrong = "wrong-pw-1234";

        assertThatThrownBy(() -> TlsContexts.load(keystore, Secret.of(wrong)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_tls_keystore_password")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(wrong)
                        .doesNotContain(TestTls.KEYSTORE_PASSWORD));
    }

    @Test
    void notAKeystoreIsConfigError() throws Exception {
        Path garbage = Files.writeString(dir.resolve("kkachi.p12"), "not a keystore");

        assertThatThrownBy(() -> TlsContexts.load(garbage, PASSWORD))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("smtpd_tls_keystore")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(TestTls.KEYSTORE_PASSWORD));
    }

    @Test
    void twoKeyEntriesIsConfigError() throws Exception {
        char[] pw = TestTls.KEYSTORE_PASSWORD.toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(TestTls.copyKeystoreTo(dir))) {
            ks.load(in, pw);
        }
        String alias = Collections.list(ks.aliases()).get(0);
        KeyStore.ProtectionParameter protection = new KeyStore.PasswordProtection(pw);
        ks.setEntry("second", ks.getEntry(alias, protection), protection);
        Path two = dir.resolve("two.p12");
        try (OutputStream out = Files.newOutputStream(two)) {
            ks.store(out, pw);
        }

        assertThatThrownBy(() -> TlsContexts.load(two, PASSWORD))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("2 private key entries");
    }

    @Test
    void noKeyEntryIsConfigError() throws Exception {
        char[] pw = TestTls.KEYSTORE_PASSWORD.toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, pw);
        Path empty = dir.resolve("empty.p12");
        try (OutputStream out = Files.newOutputStream(empty)) {
            ks.store(out, pw);
        }

        assertThatThrownBy(() -> TlsContexts.load(empty, PASSWORD))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("0 private key entries");
    }
}
