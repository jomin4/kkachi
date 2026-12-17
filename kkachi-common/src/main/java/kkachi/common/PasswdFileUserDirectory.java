package kkachi.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Users loaded from a Dovecot passwd-file style file: one {@code address:ignored} per line.
 * Domain and postmaster checks are not done here.
 */
public final class PasswdFileUserDirectory implements UserDirectory {

    private static final char BOM = '\uFEFF';

    private final Map<String, MailAddress> byKey;
    private final Set<MailAddress> users;

    private PasswdFileUserDirectory(Map<String, MailAddress> byKey) {
        this.byKey = byKey;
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
        }
        return new PasswdFileUserDirectory(byKey);
    }

    /** All users in file order. */
    public Set<MailAddress> users() {
        return users;
    }

    @Override
    public boolean exists(MailAddress address) {
        return byKey.containsKey(address.key());
    }
}
