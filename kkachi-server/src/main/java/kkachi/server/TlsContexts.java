package kkachi.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.UnrecoverableKeyException;
import java.util.Arrays;
import java.util.Collections;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import kkachi.common.ConfigException;

/**
 * Builds the server TLS context for STARTTLS (RFC 3207) from the PKCS12 file made with {@code keytool}
 * (spec 6.1 to 6.3). Every problem is a {@link ConfigException}, so the server does not start; no message
 * contains the password. The TLS versions (1.2 and 1.3 only, RFC 8996) are set on each socket by the
 * SMTP session.
 */
final class TlsContexts {

    private TlsContexts() {}

    static SSLContext load(Path keystore, Secret password) {
        String where = keystore + ": smtpd_tls_keystore: ";
        if (!Files.isRegularFile(keystore)) {
            throw new ConfigException(where + "file not found; create it with keytool (see README, STARTTLS certificate)");
        }
        char[] pw = password.chars();
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(keystore)) {
                ks.load(in, pw);
            } catch (IOException e) {
                // KeyStore.load reports a wrong password as an IOException caused by UnrecoverableKeyException.
                if (e.getCause() instanceof UnrecoverableKeyException) {
                    throw new ConfigException(keystore + ": smtpd_tls_keystore_password: wrong password", e);
                }
                throw new ConfigException(where + "cannot read as PKCS12 (wrong file or wrong"
                        + " smtpd_tls_keystore_password)", e);
            }
            // Spec 6.1: exactly one private key, otherwise it is unclear which one to use.
            long keys = 0;
            for (String alias : Collections.list(ks.aliases())) {
                if (ks.isKeyEntry(alias)) {
                    keys++;
                }
            }
            if (keys != 1) {
                throw new ConfigException(where + "needs exactly one private key entry, found " + keys
                        + " private key entries");
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pw);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), null, null);
            return context;
        } catch (UnrecoverableKeyException e) {
            throw new ConfigException(keystore + ": smtpd_tls_keystore_password: cannot unlock the private key"
                    + " (the key needs the same password as the file)", e);
        } catch (GeneralSecurityException e) {
            throw new ConfigException(where + "cannot use the keystore (" + e.getClass().getSimpleName() + ")", e);
        } finally {
            Arrays.fill(pw, '\0');
        }
    }
}
