package kkachi.common.net;

import java.net.InetAddress;

/** One {@code mynetworks} entry: a literal IP address plus a prefix length (CIDR notation). */
public record Cidr(InetAddress network, int prefixLength) {

    public static Cidr parse(String text) {
        String bad = "invalid CIDR: '" + text + "'";
        String address = text;
        int prefix = -1;
        int slash = text.indexOf('/');
        if (slash >= 0) {
            address = text.substring(0, slash);
            try {
                prefix = Integer.parseInt(text.substring(slash + 1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(bad, e);
            }
        }
        if (address.indexOf(':') < 0 && address.split("\\.", -1).length != 4) {
            throw new IllegalArgumentException(bad); // ofLiteral accepts legacy short forms such as 10.0.0
        }
        InetAddress ip;
        try {
            ip = InetAddress.ofLiteral(address); // literal IPs only, never a DNS lookup
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(bad, e);
        }
        int max = ip.getAddress().length * 8;
        if (slash < 0) {
            prefix = max;
        }
        if (prefix < 0 || prefix > max) {
            throw new IllegalArgumentException(bad);
        }
        return new Cidr(ip, prefix);
    }

    public boolean contains(InetAddress address) {
        byte[] a = address.getAddress();
        byte[] n = network.getAddress();
        if (a.length != n.length) {
            return false; // IPv4 and IPv6 never match each other
        }
        int fullBytes = prefixLength / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (a[i] != n[i]) {
                return false;
            }
        }
        int rest = prefixLength % 8;
        if (rest == 0) {
            return true;
        }
        int mask = 0xFF << (8 - rest) & 0xFF;
        return (a[fullBytes] & mask) == (n[fullBytes] & mask);
    }

    public boolean coversEverything() {
        return prefixLength == 0;
    }
}
