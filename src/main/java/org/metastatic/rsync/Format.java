package org.metastatic.rsync;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Constants and integer encoding of the librsync file formats. All integers are big-endian. */
final class Format {
    static final int DELTA_MAGIC = 0x72730236;

    static final int OP_END = 0x00;
    /** Opcodes 1 through this one are literals of that many bytes. */
    static final int OP_LITERAL_MAX_IMMEDIATE = 0x40;
    /** Literal with a 1, 2, 4 or 8 byte length, in consecutive opcodes. */
    static final int OP_LITERAL_N1 = 0x41;
    /** Copy with 1, 2, 4 or 8 byte position and length: 16 consecutive opcodes. */
    static final int OP_COPY_N1_N1 = 0x45;
    static final int OP_COPY_N8_N8 = 0x54;

    private Format() {
    }

    static int signatureMagic(WeakHash weak, StrongHash strong) {
        int base = strong == StrongHash.MD4 ? 0x72730136 : 0x72730137;
        return weak == WeakHash.RABINKARP ? base + 0x10 : base;
    }

    static void writeInt(OutputStream out, long value, int width) throws IOException {
        for (int shift = 8 * (width - 1); shift >= 0; shift -= 8) {
            out.write((int) (value >>> shift));
        }
    }

    static long readInt(InputStream in, int width) throws IOException {
        long value = 0;
        for (int i = 0; i < width; i++) {
            int b = in.read();
            if (b < 0) {
                throw new RsyncFormatException("unexpected end of data");
            }
            value = value << 8 | b;
        }
        return value;
    }

    /** Returns log2 of the number of bytes (1, 2, 4 or 8) needed to hold a non-negative value. */
    static int widthCode(long value) {
        if (value <= 0xffL) {
            return 0;
        }
        if (value <= 0xffffL) {
            return 1;
        }
        return value <= 0xffffffffL ? 2 : 3;
    }
}
