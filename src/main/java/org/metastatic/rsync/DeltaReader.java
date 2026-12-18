package org.metastatic.rsync;

import java.io.IOException;
import java.io.InputStream;

/**
 * Reads the instructions of a delta one at a time. Use this to inspect a delta or to apply it
 * to something other than a seekable channel; otherwise use {@link Rsync#patch}.
 *
 * <p>Long literals are returned in pieces, so a hostile delta cannot force a large allocation.
 */
public final class DeltaReader {
    private static final int MAX_LITERAL_PIECE = 1 << 16;

    private final InputStream in;
    private long literalRemaining;
    private boolean done;

    /**
     * Starts reading a delta. The stream is never closed, and nothing past the delta's end
     * marker is consumed.
     *
     * @param in the delta
     * @throws RsyncFormatException if the data is not a delta
     * @throws IOException          if reading fails
     */
    public DeltaReader(InputStream in) throws IOException {
        this.in = in;
        long magic = Format.readInt(in, 4);
        if (magic != Format.DELTA_MAGIC) {
            throw new RsyncFormatException(String.format("not a delta: magic 0x%08x", magic));
        }
    }

    /**
     * Returns the next instruction.
     *
     * @return the instruction, or {@code null} at the end of the delta
     * @throws RsyncFormatException if the delta is malformed or truncated
     * @throws IOException          if reading fails
     */
    public DeltaCommand next() throws IOException {
        if (literalRemaining > 0) {
            return literal();
        }
        if (done) {
            return null;
        }
        int op = (int) Format.readInt(in, 1);
        if (op == Format.OP_END) {
            done = true;
            return null;
        }
        if (op < Format.OP_COPY_N1_N1) {
            literalRemaining = op <= Format.OP_LITERAL_MAX_IMMEDIATE
                    ? op : Format.readInt(in, 1 << (op - Format.OP_LITERAL_N1));
            if (literalRemaining <= 0) {
                throw new RsyncFormatException("invalid literal length");
            }
            return literal();
        }
        if (op <= Format.OP_COPY_N8_N8) {
            int widths = op - Format.OP_COPY_N1_N1;
            long position = Format.readInt(in, 1 << (widths / 4));
            long length = Format.readInt(in, 1 << (widths % 4));
            if (position < 0 || length <= 0) {
                throw new RsyncFormatException("invalid copy command");
            }
            return new DeltaCommand.Copy(position, length);
        }
        throw new RsyncFormatException(String.format("unknown delta command 0x%02x", op));
    }

    private DeltaCommand literal() throws IOException {
        int size = (int) Math.min(literalRemaining, MAX_LITERAL_PIECE);
        byte[] data = in.readNBytes(size);
        if (data.length != size) {
            throw new RsyncFormatException("truncated literal");
        }
        literalRemaining -= size;
        return new DeltaCommand.Literal(data);
    }
}
