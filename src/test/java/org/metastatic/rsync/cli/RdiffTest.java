package org.metastatic.rsync.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RdiffTest {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private int run(byte[] stdin, Object... args) {
        String[] strings = new String[args.length];
        for (int i = 0; i < args.length; i++) {
            strings[i] = args[i].toString();
        }
        out.reset();
        return Rdiff.run(strings, new ByteArrayInputStream(stdin), new PrintStream(out),
                new PrintStream(new ByteArrayOutputStream()));
    }

    @Test
    void roundTripThroughFilesAndPipes(@TempDir Path dir) throws IOException {
        byte[] oldData = "the quick brown fox jumps over the lazy dog\n".repeat(100).getBytes();
        byte[] newData = ("a new first line\n" + new String(oldData)).getBytes();
        byte[] none = {};
        Path old = Files.write(dir.resolve("old"), oldData);
        Path changed = Files.write(dir.resolve("new"), newData);
        Path sig = dir.resolve("sig");

        assertEquals(0, run(none, "-b", "64", "-H", "md4", "--rollsum=rollsum", "signature", old, sig));
        assertEquals(0, run(newData, "delta", sig));
        byte[] delta = out.toByteArray();
        assertEquals(0, run(delta, "patch", old));
        assertArrayEquals(newData, out.toByteArray());

        // Overwriting needs -f, and is safe even when the output is the basis.
        assertEquals(1, run(delta, "patch", old, "-", old));
        assertArrayEquals(oldData, Files.readAllBytes(old));
        assertEquals(0, run(delta, "-f", "patch", old, "-", old));
        assertArrayEquals(Files.readAllBytes(changed), Files.readAllBytes(old));
    }

    @Test
    void reportsUsageErrors() {
        byte[] none = {};
        assertEquals(1, run(none));
        assertEquals(1, run(none, "frobnicate"));
        assertEquals(1, run(none, "-b", "x", "signature"));
        assertEquals(1, run(none, "delta"));
        assertEquals(0, run(none, "--help"));
    }
}
