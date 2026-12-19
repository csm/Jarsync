package org.metastatic.rsync;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

final class TestData {
    private TestData() {
    }

    static byte[] random(Random random, int length) {
        byte[] data = new byte[length];
        random.nextBytes(data);
        return data;
    }

    /** Splices, duplicates, deletes and inserts pieces of {@code data}. */
    static byte[] mutate(Random random, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pieces = random.nextInt(8);
        for (int i = 0; i < pieces; i++) {
            if (data.length > 0 && random.nextInt(4) != 0) {
                int from = random.nextInt(data.length);
                out.write(data, from, random.nextInt(data.length - from + 1));
            } else {
                out.writeBytes(random(random, random.nextInt(500)));
            }
        }
        return out.toByteArray();
    }

    /** A stream that returns only a few bytes per read, as sockets and pipes may. */
    static InputStream trickle(byte[] data, Random random) {
        return new FilterInputStream(new ByteArrayInputStream(data)) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(len, 1 + random.nextInt(97)));
            }
        };
    }

    static List<DeltaCommand> commands(byte[] delta) throws IOException {
        DeltaReader reader = new DeltaReader(new ByteArrayInputStream(delta));
        List<DeltaCommand> commands = new ArrayList<>();
        for (DeltaCommand c = reader.next(); c != null; c = reader.next()) {
            commands.add(c);
        }
        return commands;
    }
}
