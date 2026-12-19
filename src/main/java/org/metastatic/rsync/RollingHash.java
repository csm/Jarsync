package org.metastatic.rsync;

/** A checksum over a window that can slide and shrink. Matches librsync bit for bit. */
abstract class RollingHash {
    abstract void reset();

    /** Appends a byte, growing the window. */
    abstract void add(byte in);

    /** Slides the window: drops {@code out} from the front and appends {@code in}. */
    abstract void rotate(byte out, byte in);

    /** Shrinks the window by dropping {@code out} from the front. */
    abstract void rollout(byte out);

    abstract int digest();

    final void reset(byte[] data, int offset, int length) {
        reset();
        for (int i = offset; i < offset + length; i++) {
            add(data[i]);
        }
    }

    static final class Rollsum extends RollingHash {
        private static final int CHAR_OFFSET = 31;

        private int s1;
        private int s2;
        private int count;

        @Override
        void reset() {
            s1 = 0;
            s2 = 0;
            count = 0;
        }

        @Override
        void add(byte in) {
            s1 += (in & 0xff) + CHAR_OFFSET;
            s2 += s1;
            count++;
        }

        @Override
        void rotate(byte out, byte in) {
            s1 += (in & 0xff) - (out & 0xff);
            s2 += s1 - count * ((out & 0xff) + CHAR_OFFSET);
        }

        @Override
        void rollout(byte out) {
            s1 -= (out & 0xff) + CHAR_OFFSET;
            s2 -= count * ((out & 0xff) + CHAR_OFFSET);
            count--;
        }

        @Override
        int digest() {
            return (s2 << 16) | (s1 & 0xffff);
        }
    }

    static final class RabinKarp extends RollingHash {
        private static final int SEED = 1;
        private static final int MULT = 0x08104225;
        private static final int INVERSE_MULT = 0x98f009ad;
        private static final int ADJUST = 0x08104224;

        private int hash = SEED;
        /** MULT raised to the window length. */
        private int power = 1;

        @Override
        void reset() {
            hash = SEED;
            power = 1;
        }

        @Override
        void add(byte in) {
            hash = hash * MULT + (in & 0xff);
            power *= MULT;
        }

        @Override
        void rotate(byte out, byte in) {
            hash = hash * MULT + (in & 0xff) - power * ((out & 0xff) + ADJUST);
        }

        @Override
        void rollout(byte out) {
            power *= INVERSE_MULT;
            hash -= power * ((out & 0xff) + ADJUST);
        }

        @Override
        int digest() {
            return hash;
        }
    }
}
