package local.feedwatch;

import java.net.Inet6Address;
import java.net.InetAddress;

final class AllowedAddresses {
    private AllowedAddresses() {}

    static boolean isPublic(InetAddress address) {
        byte[] bytes = address.getAddress();
        int a = bytes[0] & 255;
        int b = bytes[1] & 255;
        int c = bytes[2] & 255;
        if (address instanceof Inet6Address) {
            // Permit global unicast only. Exclude special-use, transition and documentation ranges.
            return (a & 0xe0) == 0x20
                && !(a == 0x20 && b == 0x01 && c < 2)
                && !(a == 0x20 && b == 0x01 && c == 0x0d && (bytes[3] & 255) == 0xb8)
                && !(a == 0x20 && b == 0x02)
                && !(a == 0x3f && b == 0xff && (c & 0xf0) == 0);
        }
        return a > 0 && a < 224 && a != 10 && a != 127
            && !(a == 100 && b >= 64 && b < 128)
            && !(a == 169 && b == 254)
            && !(a == 172 && b >= 16 && b < 32)
            && !(a == 192 && (b == 168 || b == 0 && (c == 0 || c == 2) || b == 88 && c == 99))
            && !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
            && !(a == 203 && b == 0 && c == 113)
            && !(a == 168 && b == 63 && c == 129 && (bytes[3] & 255) == 16);
    }
}
