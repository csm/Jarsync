package org.metastatic.rsync;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * The checksums of each block of a basis file: what the other side needs to compute a delta.
 * Instances are immutable and safe to share between threads. Create one with
 * {@link Rsync#signature(Path)}, or load a saved one with {@link #read(Path)}.
 */
public final class Signature {
    private final SignatureOptions options;
    private final int[] weakSums;
    /** The strong sums, concatenated. */
    private final byte[] strongSums;
    /** Lazily built map from a weak sum to the last block in its chain. */
    private volatile Index index;

    private record Index(Map<Integer, Integer> heads, int[] next) {
    }

    private Signature(SignatureOptions options, int[] weakSums, byte[] strongSums) {
        this.options = options;
        this.weakSums = weakSums;
        this.strongSums = strongSums;
    }

    /** Collects block sums as they are produced. */
    private static final class Builder {
        private int[] weak = new int[16];
        private int count;
        private final ByteArrayOutputStream strong = new ByteArrayOutputStream();

        void add(int weakSum, byte[] strongSum, int length) {
            if (count == weak.length) {
                weak = Arrays.copyOf(weak, Math.multiplyExact(count, 2));
            }
            weak[count++] = weakSum;
            strong.write(strongSum, 0, length);
        }

        Signature build(SignatureOptions options) {
            return new Signature(options, Arrays.copyOf(weak, count), strong.toByteArray());
        }
    }

    /** Generates a signature. The options must already be resolved. */
    static Signature generate(InputStream basis, SignatureOptions options) throws IOException {
        Builder builder = new Builder();
        RollingHash weak = options.weakHash().create();
        byte[] block = new byte[options.blockLength()];
        int n;
        // readNBytes only returns short at end of stream, so only the last block can be partial.
        while ((n = basis.readNBytes(block, 0, block.length)) > 0) {
            weak.reset(block, 0, n);
            builder.add(weak.digest(), options.strongHash().digest(block, 0, n), options.strongLength());
        }
        return builder.build(options);
    }

    /**
     * Reads a signature in librsync format, consuming the stream to its end.
     *
     * @param in the source; not closed
     * @return the signature
     * @throws RsyncFormatException if the data is not a valid signature
     * @throws IOException          if reading fails
     */
    public static Signature read(InputStream in) throws IOException {
        int magic = (int) Format.readInt(in, 4);
        for (WeakHash weak : WeakHash.values()) {
            for (StrongHash strong : StrongHash.values()) {
                if (Format.signatureMagic(weak, strong) == magic) {
                    return readBlocks(in, weak, strong);
                }
            }
        }
        throw new RsyncFormatException(String.format("not a signature: magic 0x%08x", magic));
    }

    private static Signature readBlocks(InputStream in, WeakHash weak, StrongHash strong) throws IOException {
        long blockLength = Format.readInt(in, 4);
        long strongLength = Format.readInt(in, 4);
        if (blockLength < 1 || blockLength > SignatureOptions.MAX_BLOCK_LENGTH) {
            throw new RsyncFormatException("unsupported block length: " + blockLength);
        }
        if (strongLength < 1 || strongLength > strong.length()) {
            throw new RsyncFormatException("invalid strong sum length: " + strongLength);
        }
        SignatureOptions options = new SignatureOptions(weak, strong, (int) blockLength, (int) strongLength);
        Builder builder = new Builder();
        byte[] entry = new byte[4 + (int) strongLength];
        int n;
        while ((n = in.readNBytes(entry, 0, entry.length)) == entry.length) {
            builder.add(ByteBuffer.wrap(entry).getInt(),
                    Arrays.copyOfRange(entry, 4, entry.length), (int) strongLength);
        }
        if (n != 0) {
            throw new RsyncFormatException("truncated signature");
        }
        return builder.build(options);
    }

    /**
     * Reads a signature file.
     *
     * @param file the file
     * @return the signature
     * @throws RsyncFormatException if the file is not a valid signature
     * @throws IOException          if reading fails
     */
    public static Signature read(Path file) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            return read(in);
        }
    }

    /**
     * Writes this signature in librsync format.
     *
     * @param out the destination; not closed
     * @throws IOException if writing fails
     */
    public void write(OutputStream out) throws IOException {
        Format.writeInt(out, Format.signatureMagic(options.weakHash(), options.strongHash()), 4);
        Format.writeInt(out, options.blockLength(), 4);
        Format.writeInt(out, options.strongLength(), 4);
        for (int i = 0; i < weakSums.length; i++) {
            Format.writeInt(out, weakSums[i], 4);
            out.write(strongSums, i * options.strongLength(), options.strongLength());
        }
    }

    /**
     * Writes this signature to a file, replacing it atomically.
     *
     * @param file the file
     * @throws IOException if writing fails
     */
    public void write(Path file) throws IOException {
        AtomicFiles.write(file, null, out -> {
            BufferedOutputStream buffered = new BufferedOutputStream(out);
            write(buffered);
            buffered.flush();
            return null;
        });
    }

    /**
     * Returns the options.
     *
     * @return the options this signature was made with, with automatic values filled in
     */
    public SignatureOptions options() {
        return options;
    }

    /**
     * Returns the block count.
     *
     * @return the number of blocks
     */
    public int blockCount() {
        return weakSums.length;
    }

    /**
     * Finds a block with these contents.
     *
     * @param weak      the weak sum of the window
     * @param data      holds the window
     * @param offset    start of the window
     * @param length    length of the window
     * @param preferred block to choose if it matches, so that runs of copies can be merged
     * @return a block number, or -1
     */
    int find(int weak, byte[] data, int offset, int length, long preferred) {
        Index current = index();
        Integer head = current.heads.get(weak);
        if (head == null) {
            return -1;
        }
        byte[] strong = options.strongHash().digest(data, offset, length);
        if (preferred >= 0 && preferred < weakSums.length && weakSums[(int) preferred] == weak
                && strongEquals((int) preferred, strong)) {
            return (int) preferred;
        }
        for (int block = head; block >= 0; block = current.next[block]) {
            if (strongEquals(block, strong)) {
                return block;
            }
        }
        return -1;
    }

    private boolean strongEquals(int block, byte[] strong) {
        int length = options.strongLength();
        return Arrays.equals(strongSums, block * length, (block + 1) * length, strong, 0, length);
    }

    private Index index() {
        Index result = index;
        if (result == null) {
            Map<Integer, Integer> heads = new HashMap<>();
            int[] next = new int[weakSums.length];
            // Leave duplicate blocks (long runs of zeros, say) out, to keep chains short.
            Map<ByteBuffer, Integer> seen = new HashMap<>();
            int length = options.strongLength();
            for (int i = 0; i < weakSums.length; i++) {
                ByteBuffer key = ByteBuffer.allocate(4 + length).putInt(weakSums[i])
                        .put(strongSums, i * length, length).flip();
                if (seen.putIfAbsent(key, i) == null) {
                    Integer previous = heads.put(weakSums[i], i);
                    next[i] = previous == null ? -1 : previous;
                }
            }
            index = result = new Index(heads, next);
        }
        return result;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof Signature other && options.equals(other.options)
                && Arrays.equals(weakSums, other.weakSums) && Arrays.equals(strongSums, other.strongSums);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * options.hashCode() + Arrays.hashCode(weakSums)) + Arrays.hashCode(strongSums);
    }

    @Override
    public String toString() {
        return "Signature[" + options + ", blocks=" + weakSums.length + "]";
    }
}
