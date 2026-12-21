package kkachi.smtp;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * TLS material for tests only: a self-signed {@code mail.kkachi.test} keystore made with
 * {@code keytool} (PKCS12, EC secp256r1) and a client that trusts any certificate.
 */
public final class TestTls {

    /** Password of the test-only keystore; never use it for anything else. */
    public static final String KEYSTORE_PASSWORD = "kkachi-test-only";
    /** File name of the keystore resource, next to this class. */
    public static final String KEYSTORE_FILE = "test-keystore.p12";

    private TestTls() {}

    /** A server context holding the test key and certificate. */
    public static SSLContext serverContext() {
        try (InputStream in = openKeystore()) {
            char[] password = KEYSTORE_PASSWORD.toCharArray();
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(in, password);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), null, null);
            return context;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot load the test keystore", e);
        }
    }

    /** A client socket factory that trusts every certificate. Tests only. */
    public static SSLSocketFactory trustAllSocketFactory() {
        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {trustAll}, null);
            return context.getSocketFactory();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot build the test TLS client", e);
        }
    }

    /** Copies the keystore resource to {@code dir/test-keystore.p12} and returns that path. */
    public static Path copyKeystoreTo(Path dir) {
        Path target = dir.resolve(KEYSTORE_FILE);
        try (InputStream in = openKeystore()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static InputStream openKeystore() throws IOException {
        InputStream in = TestTls.class.getResourceAsStream(KEYSTORE_FILE);
        if (in == null) {
            throw new IOException("missing resource kkachi/smtp/" + KEYSTORE_FILE);
        }
        return in;
    }
}
