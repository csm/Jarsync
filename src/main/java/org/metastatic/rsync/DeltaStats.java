package org.metastatic.rsync;

/**
 * What a delta contains. The new data is {@code literalBytes + copiedBytes} long.
 *
 * @param literalBytes bytes carried in the delta itself
 * @param copiedBytes  bytes taken from the basis
 */
public record DeltaStats(long literalBytes, long copiedBytes) {
}
