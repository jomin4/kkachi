package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import kkachi.common.MailAddress;
import kkachi.common.UserDirectory;
import org.junit.jupiter.api.Test;

class RecipientPolicyTest {

    private static final Set<String> USERS = Set.of("alice@kkachi.test", "postmaster@kkachi.test");

    private final UserDirectory users = address -> USERS.contains(address.key());
    private final RecipientPolicy policy = new RecipientPolicy(Set.of("kkachi.test"), users, 2);

    private static MailAddress addr(String local, String domain) {
        return new MailAddress(local, domain);
    }

    @Test
    void acceptsLocalUser() {
        Reply r = policy.check(addr("alice", "kkachi.test"), 0);
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.enhanced()).isEqualTo("2.1.5");
        assertThat(r.lines()).containsExactly("Ok");
    }

    @Test
    void acceptsCaseVariants() {
        Reply r = policy.check(addr("ALICE", "KKACHI.TEST"), 0);
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.enhanced()).isEqualTo("2.1.5");
    }

    @Test
    void deniesForeignDomain() {
        Reply r = policy.check(addr("alice", "other.test"), 0);
        assertThat(r.code()).isEqualTo(554);
        assertThat(r.enhanced()).isEqualTo("5.7.1");
        assertThat(r.lines()).containsExactly("<alice@other.test>: Relay access denied");
    }

    @Test
    void deniesPercentHack() {
        Reply r = policy.check(addr("alice%other.test", "kkachi.test"), 0);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
        assertThat(r.lines()).containsExactly("<alice%other.test@kkachi.test>: User unknown");
    }

    @Test
    void deniesBangHack() {
        Reply r = policy.check(addr("other.test!alice", "kkachi.test"), 0);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
    }

    @Test
    void deniesAtHack() {
        Reply r = policy.check(addr("a@b", "kkachi.test"), 0);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
    }

    @Test
    void deniesUnknownUser() {
        Reply r = policy.check(addr("carol", "kkachi.test"), 0);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
        assertThat(r.lines()).containsExactly("<carol@kkachi.test>: User unknown");
    }

    @Test
    void limitCheckedBeforeDomain() {
        Reply r = policy.check(addr("alice", "other.test"), 2);
        assertThat(r.code()).isEqualTo(452);
        assertThat(r.enhanced()).isEqualTo("4.5.3");
        assertThat(r.lines()).containsExactly("Too many recipients");
    }

    @Test
    void subdomainIsNotLocal() {
        Reply r = policy.check(addr("alice", "mail.kkachi.test"), 0);
        assertThat(r.code()).isEqualTo(554);
    }

    @Test
    void lowercasesConfiguredDomains() {
        RecipientPolicy p = new RecipientPolicy(Set.of("KKACHI.TEST"), users, 2);
        assertThat(p.check(addr("alice", "kkachi.test"), 0).code()).isEqualTo(250);
    }
}
