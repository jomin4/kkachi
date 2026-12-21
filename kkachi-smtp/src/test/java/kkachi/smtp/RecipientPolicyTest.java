package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.util.List;
import java.util.Set;
import kkachi.common.net.Cidr;
import kkachi.common.MailAddress;
import kkachi.common.UserDirectory;
import org.junit.jupiter.api.Test;

class RecipientPolicyTest {

    private static final Set<String> USERS = Set.of("alice@kkachi.test", "postmaster@kkachi.test");

    private final UserDirectory users = address -> USERS.contains(address.key());
    private final RecipientPolicy policy = new RecipientPolicy(Set.of("kkachi.test"), users, 2, List.of());

    private static MailAddress addr(String local, String domain) {
        return new MailAddress(local, domain);
    }

    @Test
    void acceptsLocalUser() {
        Reply r = policy.check(addr("alice", "kkachi.test"), 0, null);
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.enhanced()).isEqualTo("2.1.5");
        assertThat(r.lines()).containsExactly("Ok");
    }

    @Test
    void acceptsCaseVariants() {
        Reply r = policy.check(addr("ALICE", "KKACHI.TEST"), 0, null);
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.enhanced()).isEqualTo("2.1.5");
    }

    @Test
    void deniesForeignDomain() {
        Reply r = policy.check(addr("alice", "other.test"), 0, null);
        assertThat(r.code()).isEqualTo(554);
        assertThat(r.enhanced()).isEqualTo("5.7.1");
        assertThat(r.lines()).containsExactly("<alice@other.test>: Relay access denied");
    }

    @Test
    void deniesPercentHack() {
        Reply r = policy.check(addr("alice%other.test", "kkachi.test"), 0, null);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
        assertThat(r.lines()).containsExactly("<alice%other.test@kkachi.test>: User unknown");
    }

    @Test
    void deniesBangHack() {
        Reply r = policy.check(addr("other.test!alice", "kkachi.test"), 0, null);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
    }

    @Test
    void deniesAtHack() {
        Reply r = policy.check(addr("a@b", "kkachi.test"), 0, null);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
    }

    @Test
    void deniesUnknownUser() {
        Reply r = policy.check(addr("carol", "kkachi.test"), 0, null);
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
        assertThat(r.lines()).containsExactly("<carol@kkachi.test>: User unknown");
    }

    @Test
    void limitCheckedBeforeDomain() {
        Reply r = policy.check(addr("alice", "other.test"), 2, null);
        assertThat(r.code()).isEqualTo(452);
        assertThat(r.enhanced()).isEqualTo("4.5.3");
        assertThat(r.lines()).containsExactly("Too many recipients");
    }

    @Test
    void subdomainIsNotLocal() {
        Reply r = policy.check(addr("alice", "mail.kkachi.test"), 0, null);
        assertThat(r.code()).isEqualTo(554);
    }

    @Test
    void lowercasesConfiguredDomains() {
        RecipientPolicy p = new RecipientPolicy(Set.of("KKACHI.TEST"), users, 2, List.of());
        assertThat(p.check(addr("alice", "kkachi.test"), 0, null).code()).isEqualTo(250);
    }

    private final RecipientPolicy relayPolicy = new RecipientPolicy(
            Set.of("kkachi.test"), users, 2, List.of(Cidr.parse("127.0.0.1/32")));

    private static InetAddress ip(String text) throws Exception {
        return InetAddress.getByName(text);
    }

    @Test
    void foreignDomainFromMynetworksIsAccepted() throws Exception {
        // RFC 5321 §3.9.2: a trusted client may relay
        Reply r = relayPolicy.check(addr("bob", "b.test"), 0, ip("127.0.0.1"));
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.enhanced()).isEqualTo("2.1.5");
        assertThat(r.lines()).containsExactly("Ok");
    }

    @Test
    void foreignDomainOutsideMynetworksIsDenied() throws Exception {
        Reply r = relayPolicy.check(addr("bob", "b.test"), 0, ip("10.0.0.5"));
        assertThat(r.code()).isEqualTo(554);
        assertThat(r.enhanced()).isEqualTo("5.7.1");
        assertThat(r.lines()).containsExactly("<bob@b.test>: Relay access denied");
    }

    @Test
    void emptyMynetworksTrustsNobody() throws Exception {
        Reply r = policy.check(addr("bob", "b.test"), 0, ip("127.0.0.1"));
        assertThat(r.code()).isEqualTo(554);
    }

    @Test
    void relayedLocalPartWithRoutingCharsIsRejected() throws Exception {
        Reply r = relayPolicy.check(addr("a%b", "b.test"), 0, ip("127.0.0.1"));
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
    }

    @Test
    void localDomainRulesUnchangedForTrustedClient() throws Exception {
        Reply r = relayPolicy.check(addr("nobody", "kkachi.test"), 0, ip("127.0.0.1"));
        assertThat(r.code()).isEqualTo(550);
        assertThat(r.enhanced()).isEqualTo("5.1.1");
    }

    @Test
    void recipientLimitStillFirst() throws Exception {
        Reply r = relayPolicy.check(addr("bob", "b.test"), 2, ip("127.0.0.1"));
        assertThat(r.code()).isEqualTo(452);
        assertThat(r.enhanced()).isEqualTo("4.5.3");
    }

    @Test
    void ipv6LoopbackIsTrusted() throws Exception {
        RecipientPolicy p = new RecipientPolicy(
                Set.of("kkachi.test"), users, 2, List.of(Cidr.parse("::1/128")));
        assertThat(p.check(addr("bob", "b.test"), 0, ip("::1")).code()).isEqualTo(250);
    }

    @Test
    void authenticatedMayRelayWithoutMynetworks() throws Exception {
        // RFC 4954 §1, RFC 6409 §4.3: an authenticated submission client may relay
        Reply r = policy.check(addr("bob", "b.test"), 0, ip("10.0.0.5"), true);
        assertThat(r.code()).isEqualTo(250);
        assertThat(r.enhanced()).isEqualTo("2.1.5");
        assertThat(r.lines()).containsExactly("Ok");
    }

    @Test
    void threeArgCheckNeverRelays() throws Exception {
        Reply r = policy.check(addr("bob", "b.test"), 0, ip("10.0.0.5"));
        assertThat(r.code()).isEqualTo(554);
        assertThat(r.enhanced()).isEqualTo("5.7.1");
        assertThat(policy.check(addr("bob", "b.test"), 0, ip("10.0.0.5"), false).code()).isEqualTo(554);
    }

    @Test
    void authenticatedStillGetsLocalChecks() throws Exception {
        Reply unknown = policy.check(addr("nobody", "kkachi.test"), 0, null, true);
        assertThat(unknown.code()).isEqualTo(550);
        assertThat(unknown.enhanced()).isEqualTo("5.1.1");

        Reply routed = policy.check(addr("a%b", "x.test"), 0, null, true);
        assertThat(routed.code()).isEqualTo(550);
        assertThat(routed.enhanced()).isEqualTo("5.1.1");

        Reply limit = policy.check(addr("bob", "b.test"), 2, null, true);
        assertThat(limit.code()).isEqualTo(452);
        assertThat(limit.enhanced()).isEqualTo("4.5.3");
    }
}
