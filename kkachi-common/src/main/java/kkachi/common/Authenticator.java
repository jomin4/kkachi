package kkachi.common;

import java.util.Optional;

/** Checks a login name and password against known users. */
public interface Authenticator {

    /**
     * Returns the user's address on success, or empty on any failure. The reason for a failure
     * (bad address syntax, unknown user, login disabled, wrong password) is not distinguishable.
     */
    Optional<MailAddress> authenticate(String login, char[] password);
}
