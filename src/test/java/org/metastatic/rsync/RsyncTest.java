package org.metastatic.rsync;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RsyncTest {
    @Test
    void randomRoundTrips() throws IOException {
        for (int seed = 0; seed < 600; seed++) {
            Random random = new Random(seed);
            SignatureOptions options = SignatureOptions.defaults()
                    .withWeakHash(WeakHash.values()[seed % 2])
                    .withStrongHash(StrongHash.values()[seed / 2 % 2])
                    .withBlockLength(1 + random.nextInt(seed % 10 == 0 ? 8 : 900));
            // Every few cases use enough data to split literals and compact the buffer.
            byte[] old = TestData.random(random, random.nextInt(seed % 50 == 0 ? 200_000 : 8000));
            byte[] changed = TestData.mutate(random, old);

            Signature signature = Rsync.signature(TestData.trickle(old, random), options);
            ByteArrayOutputStream delta = new ByteArrayOutputStream();
            DeltaStats stats = Rsync.delta(signature, TestData.trickle(changed, random), delta);

            assertEquals(changed.length, stats.literalBytes() + stats.copiedBytes(), "seed " + seed);
            assertArrayEquals(changed, Rsync.patch(old, delta.toByteArray()), "seed " + seed);
        }
    }

    @Test
    void unchangedDataBecomesOneCopy() throws IOException {
        byte[] data = TestData.random(new Random(7), 100_000);
        byte[] delta = Rsync.delta(Rsync.signature(data), data);
        assertEquals(List.of(new DeltaCommand.Copy(0, data.length)), TestData.commands(delta));
    }

    @Test
    void repeatedBlocksStillMergeIntoOneCopy() throws IOException {
        byte[] zeros = new byte[1 << 20];
        byte[] delta = Rsync.delta(Rsync.signature(zeros), zeros);
        assertEquals(List.of(new DeltaCommand.Copy(0, zeros.length)), TestData.commands(delta));
    }

    @Test
    void insertionIsCheap() {
        byte[] old = TestData.random(new Random(8), 100_000);
        byte[] changed = new byte[old.length + 10];
        System.arraycopy(old, 0, changed, 10, old.length);
        assertTrue(Rsync.delta(Rsync.signature(old), changed).length < 100);
    }

    @Test
    void emptyInputs() throws IOException {
        byte[] empty = {};
        byte[] data = {1, 2, 3};
        assertEquals(0, Rsync.signature(empty).blockCount());
        assertArrayEquals(data, Rsync.patch(empty, Rsync.delta(Rsync.signature(empty), data)));
        assertArrayEquals(empty, Rsync.patch(data, Rsync.delta(Rsync.signature(data), empty)));
    }

    @Test
    void signatureSurvivesSerialization() throws IOException {
        Signature signature = Rsync.signature(TestData.random(new Random(9), 70_000));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        signature.write(out);
        assertEquals(signature, Signature.read(new ByteArrayInputStream(out.toByteArray())));
    }

    @Test
    void rejectsMalformedSignatures() {
        for (String hex : new String[] {
            "", "deadbeef", "72730147", "727301470000000000000020", "727301477fffffff00000020",
            "727301470000010000000021", "72730147000001000000002000112233",
        }) {
            byte[] bytes = HexFormat.of().parseHex(hex);
            assertThrows(RsyncFormatException.class,
                    () -> Signature.read(new ByteArrayInputStream(bytes)), hex);
        }
    }

    @Test
    void rejectsMalformedDeltas() {
        for (String hex : new String[] {
            "", "deadbeef", "72730236", // no end marker
            "7273023605aabb", // truncated literal
            "72730236447fffffffffffffff00", // huge literal, no data
            "72730236440000000000000000", // empty literal
            "7273023645000000", // empty copy
            "7273023645020500", // copy past the end
            "7273023654ffffffffffffffff000000000000000100", // negative position
            "72730236547fffffffffffffff7fffffffffffffff00", // overflow
            "72730236ff", // unknown command
        }) {
            byte[] bytes = HexFormat.of().parseHex(hex);
            assertThrows(RsyncFormatException.class, () -> Rsync.patch(new byte[4], bytes), hex);
        }
    }

    @Test
    void patchesFileOntoItself(@TempDir Path dir) throws IOException {
        Random random = new Random(10);
        byte[] old = TestData.random(random, 300_000);
        byte[] changed = Arrays.copyOfRange(old, 1000, 250_000);
        Path file = Files.write(dir.resolve("file"), old);
        Path newFile = Files.write(dir.resolve("new"), changed);
        Path delta = dir.resolve("delta");

        Rsync.delta(Rsync.signature(file), newFile, delta);
        Rsync.patch(file, delta, file);

        assertArrayEquals(changed, Files.readAllBytes(file));
    }

    @Test
    void failedPatchLeavesTargetAlone(@TempDir Path dir) throws IOException {
        Path file = Files.write(dir.resolve("file"), new byte[] {1, 2, 3});
        Path delta = Files.write(dir.resolve("delta"), HexFormat.of().parseHex("7273023601aa"));

        assertThrows(RsyncFormatException.class, () -> Rsync.patch(file, delta, file));

        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(file));
        try (Stream<Path> entries = Files.list(dir)) {
            assertEquals(2, entries.count(), "temporary file left behind");
        }
    }

    @Test
    void rejectsBadOptions() {
        SignatureOptions defaults = SignatureOptions.defaults();
        assertThrows(IllegalArgumentException.class, () -> defaults.withBlockLength(-1));
        assertThrows(IllegalArgumentException.class, () -> defaults.withStrongLength(33));
        assertThrows(IllegalArgumentException.class,
                () -> defaults.withStrongHash(StrongHash.MD4).withStrongLength(17));
    }
}
