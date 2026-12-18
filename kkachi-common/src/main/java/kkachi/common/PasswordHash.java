package kkachi.common;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * {@code {PBKDF2-SHA256}} password hash for the users file, in the form
 * {@code {PBKDF2-SHA256}{iterations}${salt}${hash}} with unpadded standard Base64.
 * PBKDF2 is specified in RFC 2898 section 5.2.
 */
public final class PasswordHash {

    static final String SCHEME = "{PBKDF2-SHA256}";
    static final int DEFAULT_ITERATIONS = 600_000;

    private static final int MIN_ITERATIONS = 1_000;
    private static final int MAX_ITERATIONS = 10_000_000;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final int MAX_ITERATIONS_DIGITS = 8;
    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final int iterations;
    private final byte[] salt;
    private final byte[] hash;

    private PasswordHash(int iterations, byte[] salt, byte[] hash) {
        this.iterations = iterations;
        this.salt = salt;
        this.hash = hash;
    }

    /** Hashes a new password with a fresh random salt and {@link #DEFAULT_ITERATIONS}. */
    public static String create(char[] password) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] hash = derive(password, salt, DEFAULT_ITERATIONS);
        Base64.Encoder encoder = Base64.getEncoder().withoutPadding();
        return SCHEME + DEFAULT_ITERATIONS + "$" + encoder.encodeToString(salt) + "$"
                + encoder.encodeToString(hash);
    }

    /**
     * Parses a stored hash field.
     *
     * @throws IllegalArgumentException if the field is malformed; the message never echoes the input
     */
    public static PasswordHash parse(String field) {
        if (!field.startsWith(SCHEME)) {
            throw new IllegalArgumentException("unsupported password hash scheme");
        }
        String[] parts = field.substring(SCHEME.length()).split("\\$", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("malformed password hash");
        }
        int iterations = parseIterations(parts[0]);
        byte[] salt = decodeExactly(parts[1], SALT_BYTES);
        byte[] hash = decodeExactly(parts[2], HASH_BYTES);
        return new PasswordHash(iterations, salt, hash);
    }

    /** Compares in constant time against this hash. */
    public boolean matches(char[] password) {
        return MessageDigest.isEqual(derive(password, salt, iterations), hash);
    }

    static byte[] derive(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, HASH_BYTES * 8);
        try {
            return SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(KDF_ALGORITHM + " is not available", e);
        } finally {
            spec.clearPassword();
        }
    }

    private static int parseIterations(String text) {
        boolean digitsOnly = text.chars().allMatch(c -> c >= '0' && c <= '9');
        if (text.isEmpty() || text.length() > MAX_ITERATIONS_DIGITS || !digitsOnly) {
            throw new IllegalArgumentException("malformed iteration count");
        }
        int iterations = Integer.parseInt(text);
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new IllegalArgumentException("iteration count out of range");
        }
        return iterations;
    }

    private static byte[] decodeExactly(String text, int expectedLength) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("malformed base64 in password hash");
        }
        if (bytes.length != expectedLength) {
            throw new IllegalArgumentException("unexpected length in password hash");
        }
        return bytes;
    }
}
