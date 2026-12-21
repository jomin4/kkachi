package kkachi.smtp;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

/**
 * A decoded SASL PLAIN message (RFC 4616 §2): {@code [authzid] NUL authcid NUL passwd}.
 *
 * @param authzid the authorization identity, empty when not given
 * @param authcid the authentication identity (login name)
 * @param password the password; the caller clears it after use
 */
record SaslPlain(String authzid, String authcid, char[] password) {

    /**
     * Parses the base64-decoded message. RFC 4616 §2: exactly two NULs, UTF-8, and non-empty
     * authcid and passwd; anything else is empty.
     */
    static Optional<SaslPlain> parse(byte[] decoded) {
        int first = indexOfNul(decoded, 0);
        int second = first < 0 ? -1 : indexOfNul(decoded, first + 1);
        if (second < 0 || indexOfNul(decoded, second + 1) >= 0) {
            return Optional.empty();
        }
        if (second == first + 1 || second == decoded.length - 1) {
            return Optional.empty(); // RFC 4616 §2: authcid and passwd are 1*SAFE
        }
        try {
            String authzid = decode(decoded, 0, first).toString();
            String authcid = decode(decoded, first + 1, second).toString();
            CharBuffer pw = decode(decoded, second + 1, decoded.length);
            char[] password = new char[pw.remaining()];
            pw.get(password);
            Arrays.fill(pw.array(), '\0');
            return Optional.of(new SaslPlain(authzid, authcid, password));
        } catch (CharacterCodingException e) {
            return Optional.empty(); // RFC 4616 §2: the message is UTF-8
        }
    }

    /** Strict UTF-8 decoding (RFC 4616 §2); malformed bytes are an error, not U+FFFD. */
    static CharBuffer decode(byte[] bytes, int from, int to) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, from, to - from));
    }

    private static int indexOfNul(byte[] bytes, int from) {
        for (int i = from; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                return i;
            }
        }
        return -1;
    }

    /** Never shows the password. */
    @Override
    public String toString() {
        return "SaslPlain[authzid=" + authzid + ", authcid=" + authcid + ", password=***]";
    }
}
