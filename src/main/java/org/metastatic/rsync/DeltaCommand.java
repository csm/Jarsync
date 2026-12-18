package org.metastatic.rsync;

/** One instruction of a delta, as returned by {@link DeltaReader}. */
public sealed interface DeltaCommand {
    /**
     * Append bytes of the basis to the result.
     *
     * @param position offset in the basis
     * @param length   number of bytes, greater than zero
     */
    record Copy(long position, long length) implements DeltaCommand {
    }

    /**
     * Append new bytes to the result. The array is not copied; it belongs to the receiver.
     *
     * @param data the bytes
     */
    record Literal(byte[] data) implements DeltaCommand {
    }
}
