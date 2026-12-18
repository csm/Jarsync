package org.metastatic.rsync;

import java.util.Objects;

/**
 * How to compute a {@link Signature}. Start from {@link #defaults()} and override as needed.
 * The defaults match those of {@code rdiff} 2.3.
 *
 * @param weakHash     the rolling checksum
 * @param strongHash   the strong checksum
 * @param blockLength  bytes per block, or 0 to choose from the size of the basis
 * @param strongLength bytes of the strong checksum to keep, or 0 for all of them. Shorter sums
 *                     make smaller signatures but raise the chance of a silently wrong result.
 */
public record SignatureOptions(WeakHash weakHash, StrongHash strongHash, int blockLength, int strongLength) {
    /** The largest supported block length. */
    public static final int MAX_BLOCK_LENGTH = 1 << 26;

    private static final int UNKNOWN_SIZE_BLOCK_LENGTH = 2048;

    /**
     * Validates the options.
     *
     * @throws IllegalArgumentException if a length is out of range
     */
    public SignatureOptions {
        Objects.requireNonNull(weakHash, "weakHash");
        Objects.requireNonNull(strongHash, "strongHash");
        if (blockLength < 0 || blockLength > MAX_BLOCK_LENGTH) {
            throw new IllegalArgumentException("block length out of range: " + blockLength);
        }
        if (strongLength < 0 || strongLength > strongHash.length()) {
            throw new IllegalArgumentException("strong sum length out of range: " + strongLength);
        }
    }

    /**
     * Returns the default options: RabinKarp and BLAKE2b, with automatic lengths.
     *
     * @return the defaults
     */
    public static SignatureOptions defaults() {
        return new SignatureOptions(WeakHash.RABINKARP, StrongHash.BLAKE2B, 0, 0);
    }

    /**
     * Chooses the rolling checksum.
     *
     * @param hash the rolling checksum
     * @return a copy using {@code hash}
     */
    public SignatureOptions withWeakHash(WeakHash hash) {
        return new SignatureOptions(hash, strongHash, blockLength, strongLength);
    }

    /**
     * Chooses the strong checksum.
     *
     * @param hash the strong checksum
     * @return a copy using {@code hash}
     */
    public SignatureOptions withStrongHash(StrongHash hash) {
        return new SignatureOptions(weakHash, hash, blockLength, strongLength);
    }

    /**
     * Chooses the block length.
     *
     * @param length bytes per block, or 0 for automatic
     * @return a copy using {@code length}
     */
    public SignatureOptions withBlockLength(int length) {
        return new SignatureOptions(weakHash, strongHash, length, strongLength);
    }

    /**
     * Chooses the strong sum length.
     *
     * @param length bytes of strong sum to keep, or 0 for all
     * @return a copy using {@code length}
     */
    public SignatureOptions withStrongLength(int length) {
        return new SignatureOptions(weakHash, strongHash, blockLength, length);
    }

    /** Fills in automatic values. A negative size means unknown. */
    SignatureOptions resolve(long basisSize) {
        int block = blockLength;
        if (block == 0) {
            if (basisSize < 0) {
                block = UNKNOWN_SIZE_BLOCK_LENGTH;
            } else if (basisSize <= 256 * 256) {
                block = 256;
            } else {
                // librsync's recommendation: about sqrt(size), in multiples of 128.
                block = (int) Math.min(MAX_BLOCK_LENGTH, (long) Math.sqrt((double) basisSize) & ~127L);
            }
        }
        return new SignatureOptions(weakHash, strongHash, block,
                strongLength == 0 ? strongHash.length() : strongLength);
    }
}
