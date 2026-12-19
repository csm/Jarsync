package org.metastatic.rsync;

/** The strong checksum used to confirm that a candidate block really matches. */
public enum StrongHash {
    /** BLAKE2b with a 256-bit output. The default. */
    BLAKE2B(32),
    /** MD4. Broken as a hash function; use only to talk to old librsync versions. */
    MD4(16);

    private final int length;

    StrongHash(int length) {
        this.length = length;
    }

    /**
     * Returns the length.
     *
     * @return the full length of this checksum, in bytes
     */
    public int length() {
        return length;
    }

    byte[] digest(byte[] data, int offset, int count) {
        return this == BLAKE2B ? Blake2b.digest256(data, offset, count) : Md4.digest(data, offset, count);
    }
}
