package org.metastatic.rsync;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The three steps of an rsync transfer.
 *
 * <ol>
 *   <li>The side holding the old data (the <em>basis</em>) computes a {@link Signature}.</li>
 *   <li>The side holding the new data uses that signature to compute a <em>delta</em>.</li>
 *   <li>The side holding the basis applies the delta to reconstruct the new data.</li>
 * </ol>
 *
 * <pre>{@code
 * Signature signature = Rsync.signature(oldFile);
 * Rsync.delta(signature, newFile, deltaFile);
 * Rsync.patch(oldFile, deltaFile, resultFile);
 * }</pre>
 *
 * <p>Methods that take streams read and write them but never close them. Methods that take
 * an output {@link Path} write to a temporary file and move it into place on success, so a
 * failure leaves any existing file untouched, and the output may be the same file as an input.
 *
 * <p>Neither the delta format nor this class verifies the reconstructed data as a whole. If you
 * need that guarantee, compare a hash of the result with one computed from the new data.
 */
public final class Rsync {
    private Rsync() {
    }

    /**
     * Computes the signature of a file, with a block length suited to its size.
     *
     * @param basis the file holding the old data
     * @return the signature
     * @throws IOException if the file cannot be read
     */
    public static Signature signature(Path basis) throws IOException {
        return signature(basis, SignatureOptions.defaults());
    }

    /**
     * Computes the signature of a file.
     *
     * @param basis   the file holding the old data
     * @param options how to compute it
     * @return the signature
     * @throws IOException if the file cannot be read
     */
    public static Signature signature(Path basis, SignatureOptions options) throws IOException {
        long size = Files.isRegularFile(basis) ? Files.size(basis) : -1;
        try (InputStream in = Files.newInputStream(basis)) {
            return Signature.generate(in, options.resolve(size));
        }
    }

    /**
     * Computes the signature of a stream, reading it to its end.
     *
     * @param basis   the old data
     * @param options how to compute it; an unset block length means 2048
     * @return the signature
     * @throws IOException if reading fails
     */
    public static Signature signature(InputStream basis, SignatureOptions options) throws IOException {
        return Signature.generate(basis, options.resolve(-1));
    }

    /**
     * Computes the signature of a byte array.
     *
     * @param basis the old data
     * @return the signature
     */
    public static Signature signature(byte[] basis) {
        try {
            return Signature.generate(new ByteArrayInputStream(basis),
                    SignatureOptions.defaults().resolve(basis.length));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Writes the delta that turns the basis described by {@code signature} into {@code newData}.
     * Memory use depends on the block length and signature, not on the size of the data.
     *
     * @param signature the signature of the old data
     * @param newData   the new data, read to its end
     * @param delta     where to write the delta
     * @return what the delta contains
     * @throws IOException if reading or writing fails
     */
    public static DeltaStats delta(Signature signature, InputStream newData, OutputStream delta)
            throws IOException {
        return new DeltaGenerator(signature, delta).run(newData);
    }

    /**
     * Writes a delta file.
     *
     * @param signature the signature of the old data
     * @param newFile   the file holding the new data
     * @param deltaFile the delta file to create or replace
     * @return what the delta contains
     * @throws IOException if reading or writing fails
     */
    public static DeltaStats delta(Signature signature, Path newFile, Path deltaFile) throws IOException {
        try (InputStream in = Files.newInputStream(newFile)) {
            return AtomicFiles.write(deltaFile, newFile, out -> delta(signature, in, out));
        }
    }

    /**
     * Writes a delta file for new data read from a stream.
     *
     * @param signature the signature of the old data
     * @param newData   the new data, read to its end
     * @param deltaFile the delta file to create or replace
     * @return what the delta contains
     * @throws IOException if reading or writing fails
     */
    public static DeltaStats delta(Signature signature, InputStream newData, Path deltaFile) throws IOException {
        return AtomicFiles.write(deltaFile, null, out -> delta(signature, newData, out));
    }

    /**
     * Computes a delta in memory.
     *
     * @param signature the signature of the old data
     * @param newData   the new data
     * @return the delta
     */
    public static byte[] delta(Signature signature, byte[] newData) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            delta(signature, new ByteArrayInputStream(newData), out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /**
     * Applies a delta to a basis.
     *
     * @param basis  the old data; must be seekable, and its position is changed
     * @param delta  the delta; read up to and including its end marker
     * @param result where to write the new data
     * @throws RsyncFormatException if the delta is malformed or does not fit the basis
     * @throws IOException          if reading or writing fails
     */
    public static void patch(SeekableByteChannel basis, InputStream delta, OutputStream result)
            throws IOException {
        DeltaReader reader = new DeltaReader(delta);
        ByteBuffer buffer = ByteBuffer.allocate(1 << 16);
        long size = basis.size();
        for (DeltaCommand command = reader.next(); command != null; command = reader.next()) {
            if (command instanceof DeltaCommand.Literal literal) {
                result.write(literal.data());
                continue;
            }
            DeltaCommand.Copy copy = (DeltaCommand.Copy) command;
            if (copy.position() > size || copy.length() > size - copy.position()) {
                throw new RsyncFormatException("delta copies past the end of the basis: " + copy);
            }
            basis.position(copy.position());
            for (long remaining = copy.length(); remaining > 0; ) {
                buffer.clear().limit((int) Math.min(buffer.capacity(), remaining));
                int n = basis.read(buffer);
                if (n < 0) {
                    throw new RsyncFormatException("basis shrank while being read");
                }
                result.write(buffer.array(), 0, n);
                remaining -= n;
            }
        }
    }

    /**
     * Applies a delta file to a basis file.
     *
     * @param basis  the file holding the old data
     * @param delta  the delta file
     * @param result the file to create or replace; may be {@code basis}
     * @throws RsyncFormatException if the delta is malformed or does not fit the basis
     * @throws IOException          if reading or writing fails
     */
    public static void patch(Path basis, Path delta, Path result) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(delta))) {
            patch(basis, in, result);
        }
    }

    /**
     * Applies a delta read from a stream to a basis file.
     *
     * @param basis  the file holding the old data
     * @param delta  the delta; read up to and including its end marker
     * @param result the file to create or replace; may be {@code basis}
     * @throws RsyncFormatException if the delta is malformed or does not fit the basis
     * @throws IOException          if reading or writing fails
     */
    public static void patch(Path basis, InputStream delta, Path result) throws IOException {
        try (FileChannel channel = FileChannel.open(basis)) {
            AtomicFiles.write(result, basis, out -> {
                patch(channel, delta, out);
                return null;
            });
        }
    }

    /**
     * Applies a delta in memory.
     *
     * @param basis the old data
     * @param delta the delta
     * @return the new data
     * @throws RsyncFormatException if the delta is malformed or does not fit the basis
     */
    public static byte[] patch(byte[] basis, byte[] delta) throws RsyncFormatException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try {
            patch(new ByteArrayChannel(basis), new ByteArrayInputStream(delta), result);
        } catch (RsyncFormatException e) {
            throw e;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result.toByteArray();
    }
}
