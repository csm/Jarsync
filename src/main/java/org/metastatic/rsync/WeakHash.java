package org.metastatic.rsync;

/** The rolling checksum used to find candidate blocks. */
public enum WeakHash {
    /** librsync's RabinKarp hash. The default, with far fewer collisions than {@link #ROLLSUM}. */
    RABINKARP,
    /** The original rsync checksum, as used by librsync before 2.2. */
    ROLLSUM;

    RollingHash create() {
        return this == RABINKARP ? new RollingHash.RabinKarp() : new RollingHash.Rollsum();
    }
}
