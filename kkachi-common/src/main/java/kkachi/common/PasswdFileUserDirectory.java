package kkachi.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Users loaded from a Dovecot passwd-file style file: one {@code address:password-hash} per line.
 * An empty hash field disables login for that user. Domain and postmaster checks are not done here.
 */
public final class PasswdFileUserDirectory implements UserDirectory, Authenticator {

    private static final char BOM = '\uFEFF';

    private final Map<String, MailAddress> byKey;
    private final Map<String, Optional<PasswordHash>> hashes;
    private final PasswordHash dummyHash;
    private final Set<MailAddress> users;

    private PasswdFileUserDirectory(
            Map<String, MailAddress> byKey, Map<String, Optional<PasswordHash>> hashes) {
        this.byKey = byKey;
        this.hashes = hashes;
        // Used for every failure path so that all of them cost one hash comparison.
        this.dummyHash = PasswordHash.parse(PasswordHash.create(randomPassword()));
        this.users = Collections.unmodifiableSet(new LinkedHashSet<>(byKey.values()));
    }

    /** Loads the file as UTF-8, tolerating a leading BOM and CRLF or LF line ends. */
    public static PasswdFileUserDirectory load(Path file) throws IOException {
        String name = String.valueOf(file.getFileName());
        String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        if (!content.isEmpty() && content.charAt(0) == BOM) {
            content = content.substring(1);
        }
        List<String> lines = content.lines().toList();
        Map<String, MailAddress> byKey = new LinkedHashMap<>();
        Map<String, Optional<PasswordHash>> hashes = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            int lineNumber = i + 1;
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                throw new ConfigException(name + ":" + lineNumber + ": missing ':'");
            }
            String text = line.substring(0, colon).strip();
            MailAddress address;
            try {
                address = MailAddress.parse(text);
            } catch (AddressSyntaxException e) {
                throw new ConfigException(
                        name + ":" + lineNumber + ": invalid address \"" + text + "\"", e);
            }
            if (byKey.putIfAbsent(address.key(), address) != null) {
                throw new ConfigException(
                        name + ":" + lineNumber + ": duplicate address \"" + text + "\"");
            }
            String field = line.substring(colon + 1).strip();
            Optional<PasswordHash> hash;
            if (field.isEmpty()) {
                hash = Optional.empty();
            } else {
                try {
                    hash = Optional.of(PasswordHash.parse(field));
                } catch (IllegalArgumentException e) {
                    // The cause message is fixed text and never contains the field.
                    throw new ConfigException(
                            name + ":" + lineNumber + ": invalid password field", e);
                }
            }
            hashes.put(address.key(), hash);
        }
        return new PasswdFileUserDirectory(byKey, hashes);
    }

    private static char[] randomPassword() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes).toCharArray();
    }

    /** All users in file order. */
    public Set<MailAddress> users() {
        return users;
    }

    @Override
    public boolean exists(MailAddress address) {
        return byKey.containsKey(address.key());
    }

    @Override
    public Optional<MailAddress> authenticate(String login, char[] password) {
        MailAddress address = null;
        try {
            address = MailAddress.parse(login);
        } catch (AddressSyntaxException e) {
            // Falls through to the dummy comparison below; the caller sees a plain failure.
        }
        Optional<PasswordHash> stored = address == null
                ? Optional.empty() : hashes.getOrDefault(address.key(), Optional.empty());
        // Exactly one comparison on every path, so timing does not reveal the failure reason.
        boolean ok = stored.orElse(dummyHash).matches(password);
        if (ok && stored.isPresent()) {
            return Optional.of(byKey.get(address.key()));
        }
        return Optional.empty();
    }
}
