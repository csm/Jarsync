package org.metastatic.rsync;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Scans new data for blocks of the basis and writes the delta. Single use. */
final class DeltaGenerator {
    /** Longer runs of new data are split, so memory use stays bounded. */
    private static final int MAX_LITERAL = 1 << 15;

    private final Signature signature;
    private final OutputStream out;

    /** A copy not yet written, in case the next match extends it. */
    private long copyPosition;
    private long copyLength;

    private long literalBytes;
    private long copiedBytes;

    DeltaGenerator(Signature signature, OutputStream out) {
        this.signature = signature;
        this.out = new BufferedOutputStream(out);
    }

    DeltaStats run(InputStream in) throws IOException {
        int blockLength = signature.options().blockLength();
        RollingHash weak = signature.options().weakHash().create();
        // Holds [literal, position) unmatched bytes, then the window, then read-ahead.
        byte[] buffer = new byte[MAX_LITERAL + 2 * blockLength];
        int literal = 0;
        int position = 0;
        int end = 0;
        int window = 0; // 0 means the rolling hash must be recomputed
        boolean eof = false;

        Format.writeInt(out, Format.DELTA_MAGIC, 4);
        while (true) {
            // Keep a full window plus the byte that will roll in next.
            while (!eof && end - position <= blockLength) {
                if (end == buffer.length) {
                    System.arraycopy(buffer, literal, buffer, 0, end - literal);
                    position -= literal;
                    end -= literal;
                    literal = 0;
                }
                int n = in.read(buffer, end, buffer.length - end);
                if (n < 0) {
                    eof = true;
                } else {
                    end += n;
                }
            }
            if (position == end) {
                break;
            }
            if (window == 0) {
                window = Math.min(blockLength, end - position);
                weak.reset(buffer, position, window);
            }
            long preferred = copyLength > 0 && (copyPosition + copyLength) % blockLength == 0
                    ? (copyPosition + copyLength) / blockLength : -1;
            int block = signature.find(weak.digest(), buffer, position, window, preferred);
            if (block >= 0) {
                writeLiteral(buffer, literal, position - literal);
                addCopy((long) block * blockLength, window);
                position += window;
                literal = position;
                window = 0;
            } else {
                if (position + window < end) {
                    weak.rotate(buffer[position], buffer[position + window]);
                } else {
                    // At the end of the data the window shrinks, to find a short last block.
                    weak.rollout(buffer[position]);
                    window--;
                }
                position++;
                if (position - literal == MAX_LITERAL) {
                    writeLiteral(buffer, literal, MAX_LITERAL);
                    literal = position;
                }
            }
        }
        writeLiteral(buffer, literal, position - literal);
        writeCopy();
        out.write(Format.OP_END);
        out.flush();
        return new DeltaStats(literalBytes, copiedBytes);
    }

    private void addCopy(long position, int length) throws IOException {
        copiedBytes += length;
        if (copyLength > 0 && copyPosition + copyLength == position) {
            copyLength += length;
        } else {
            writeCopy();
            copyPosition = position;
            copyLength = length;
        }
    }

    private void writeCopy() throws IOException {
        if (copyLength == 0) {
            return;
        }
        int positionWidth = Format.widthCode(copyPosition);
        int lengthWidth = Format.widthCode(copyLength);
        out.write(Format.OP_COPY_N1_N1 + 4 * positionWidth + lengthWidth);
        Format.writeInt(out, copyPosition, 1 << positionWidth);
        Format.writeInt(out, copyLength, 1 << lengthWidth);
        copyLength = 0;
    }

    private void writeLiteral(byte[] data, int offset, int length) throws IOException {
        if (length == 0) {
            return;
        }
        writeCopy();
        if (length <= Format.OP_LITERAL_MAX_IMMEDIATE) {
            out.write(length);
        } else {
            int width = Format.widthCode(length);
            out.write(Format.OP_LITERAL_N1 + width);
            Format.writeInt(out, length, 1 << width);
        }
        out.write(data, offset, length);
        literalBytes += length;
    }
}
