package org.metastatic.rsync;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;

class HashTest {
    private static String hash(StrongHash hash, String input) {
        byte[] data = input.getBytes(US_ASCII);
        return HexFormat.of().formatHex(hash.digest(data, 0, data.length));
    }

    @Test
    void md4MatchesRfc1320() {
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", hash(StrongHash.MD4, ""));
        assertEquals("a448017aaf21d8525fc10ae87aa6729d", hash(StrongHash.MD4, "abc"));
        assertEquals("d9130a8164549fe818874806e1c7014b", hash(StrongHash.MD4, "message digest"));
        assertEquals("e33b4ddc9c38f2199c3e7b164fcc0536", hash(StrongHash.MD4, "1234567890".repeat(8)));
    }

    @Test
    void blake2bMatchesReference() {
        assertEquals("0e5751c026e543b2e8ab2eb06099daa1d1e5df47778f7787faab45cdf12fe3a8",
                hash(StrongHash.BLAKE2B, ""));
        assertEquals("bddd813c634239723171ef3fee98579b94964e3bb1cb3e427262c8c068d52319",
                hash(StrongHash.BLAKE2B, "abc"));
    }

    @Test
    void rollingUpdatesMatchRecomputation() {
        byte[] data = new byte[5000];
        new Random(1).nextBytes(data);
        for (WeakHash kind : WeakHash.values()) {
            int window = 700;
            RollingHash rolling = kind.create();
            RollingHash fresh = kind.create();
            rolling.reset(data, 0, window);
            for (int start = 1; start + window <= data.length; start++) {
                rolling.rotate(data[start - 1], data[start + window - 1]);
                fresh.reset(data, start, window);
                assertEquals(fresh.digest(), rolling.digest(), kind + " at " + start);
            }
            for (int start = data.length - window + 1; start < data.length; start++) {
                rolling.rollout(data[start - 1]);
                fresh.reset(data, start, data.length - start);
                assertEquals(fresh.digest(), rolling.digest(), kind + " tail at " + start);
            }
        }
    }
}
