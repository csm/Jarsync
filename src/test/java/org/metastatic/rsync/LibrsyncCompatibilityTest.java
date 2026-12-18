package org.metastatic.rsync;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LibrsyncCompatibilityTest {
    private static byte[] resource(String name) throws IOException {
        try (InputStream in = LibrsyncCompatibilityTest.class.getResourceAsStream("/rdiff/" + name)) {
            return in.readAllBytes();
        }
    }

    /** The fixtures were written by rdiff 2.3.4 with a block length of 256. */
    @ParameterizedTest
    @CsvSource({"BLAKE2B, RABINKARP, blake2-rabinkarp", "BLAKE2B, ROLLSUM, blake2-rollsum",
            "MD4, RABINKARP, md4-rabinkarp", "MD4, ROLLSUM, md4-rollsum"})
    void matchesRecordedRdiffOutput(StrongHash strong, WeakHash weak, String name) throws IOException {
        byte[] old = resource("old.bin");
        byte[] changed = resource("new.bin");
        SignatureOptions options = SignatureOptions.defaults()
                .withStrongHash(strong).withWeakHash(weak).withBlockLength(256);

        Signature signature = Signature.generate(new java.io.ByteArrayInputStream(old), options.resolve(old.length));
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        signature.write(written);

        assertArrayEquals(resource(name + ".sig"), written.toByteArray());
        assertArrayEquals(changed, Rsync.patch(old, resource(name + ".delta")));
        assertArrayEquals(resource(name + ".delta"), Rsync.delta(signature, changed));
    }

    /** Exchanges files with an installed rdiff, if there is one. */
    @Test
    void interoperatesWithInstalledRdiff(@TempDir Path dir) throws Exception {
        assumeTrue(rdiffInstalled(), "rdiff is not installed");
        Path old = dir.resolve("old");
        Path changed = dir.resolve("new");
        for (int seed = 0; seed < 60; seed++) {
            Random random = new Random(seed);
            byte[] oldData = TestData.random(random, random.nextInt(seed % 10 == 0 ? 400_000 : 20_000));
            byte[] newData = TestData.mutate(random, oldData);
            Files.write(old, oldData);
            Files.write(changed, newData);
            WeakHash weak = WeakHash.values()[seed % 2];
            StrongHash strong = StrongHash.values()[seed / 2 % 2];
            int block = seed % 3 == 0 ? 0 : 1 + random.nextInt(1000);
            SignatureOptions options = SignatureOptions.defaults()
                    .withWeakHash(weak).withStrongHash(strong).withBlockLength(block);

            Path theirSignature = dir.resolve("sig");
            rdiff("-f", "-H", strong == StrongHash.MD4 ? "md4" : "blake2", "-R", weak.name().toLowerCase(),
                    "-b", String.valueOf(block), "signature", old.toString(), theirSignature.toString());
            Signature ourSignature = Rsync.signature(old, options);
            // rdiff picks the same automatic block length only for some sizes, so compare when it is given.
            if (block != 0) {
                assertEquals(ourSignature, Signature.read(theirSignature), "seed " + seed);
            }

            // Their signature, our delta, their patch.
            Path delta = dir.resolve("delta");
            Path result = dir.resolve("result");
            Rsync.delta(Signature.read(theirSignature), changed, delta);
            rdiff("-f", "patch", old.toString(), delta.toString(), result.toString());
            assertArrayEquals(newData, Files.readAllBytes(result), "their patch, seed " + seed);

            // Our signature, their delta, our patch.
            ourSignature.write(theirSignature);
            rdiff("-f", "delta", theirSignature.toString(), changed.toString(), delta.toString());
            Rsync.patch(old, delta, result);
            assertArrayEquals(newData, Files.readAllBytes(result), "our patch, seed " + seed);
        }
    }

    private static boolean rdiffInstalled() {
        try {
            rdiff("--version");
            return true;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    private static void rdiff(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("rdiff"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        assertEquals(0, process.waitFor(), String.join(" ", command));
    }
}
