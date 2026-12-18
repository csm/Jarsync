package org.metastatic.rsync;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** MD4, as specified in RFC 1320. */
final class Md4 {
    private static final int[][] ORDER = {
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
        {0, 4, 8, 12, 1, 5, 9, 13, 2, 6, 10, 14, 3, 7, 11, 15},
        {0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15},
    };
    private static final int[][] SHIFT = {{3, 7, 11, 19}, {3, 5, 9, 13}, {3, 9, 11, 15}};
    private static final int[] CONSTANT = {0, 0x5a827999, 0x6ed9eba1};

    private Md4() {
    }

    static byte[] digest(byte[] data, int offset, int length) {
        // Pad with 0x80, zeros, and the bit length to a multiple of 64 bytes.
        int padded = (length + 8) / 64 * 64 + 64;
        ByteBuffer message = ByteBuffer.allocate(padded).order(ByteOrder.LITTLE_ENDIAN);
        message.put(data, offset, length).put((byte) 0x80);
        message.putLong(padded - 8, (long) length * 8);

        int[] state = {0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476};
        int[] x = new int[16];
        for (int block = 0; block < padded; block += 64) {
            for (int i = 0; i < 16; i++) {
                x[i] = message.getInt(block + 4 * i);
            }
            int[] v = state.clone();
            for (int round = 0; round < 3; round++) {
                for (int i = 0; i < 16; i++) {
                    // The target register cycles a, d, c, b.
                    int t = (4 - i % 4) % 4;
                    int b = v[(t + 1) % 4];
                    int c = v[(t + 2) % 4];
                    int d = v[(t + 3) % 4];
                    int f = switch (round) {
                        case 0 -> (b & c) | (~b & d);
                        case 1 -> (b & c) | (b & d) | (c & d);
                        default -> b ^ c ^ d;
                    };
                    v[t] = Integer.rotateLeft(v[t] + f + x[ORDER[round][i]] + CONSTANT[round], SHIFT[round][i % 4]);
                }
            }
            for (int i = 0; i < 4; i++) {
                state[i] += v[i];
            }
        }
        ByteBuffer out = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        for (int word : state) {
            out.putInt(word);
        }
        return out.array();
    }
}
