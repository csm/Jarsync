package org.metastatic.rsync.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.metastatic.rsync.*;

/**
 * Compatibility with librsync, using its MD4 and "rollsum" signature format.
 */
public class RdiffCompatibilityTest
{
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @BeforeClass
    public static void addProvider()
    {
        Security.addProvider(new JarsyncProvider());
    }

    private static byte[] resource(String name) throws IOException
    {
        try (InputStream in = RdiffCompatibilityTest.class.getResourceAsStream("/rdiff/" + name))
        {
            return in.readAllBytes();
        }
    }

    /** Written by rdiff 2.3.4 with -H md4 -R rollsum -b 256. */
    @Test
    public void signatureMatchesRecordedRdiffSignature() throws Exception
    {
        Rdiff rdiff = new Rdiff();
        // Takes the block and strong sum lengths from the recorded signature.
        rdiff.readSignatures(new ByteArrayInputStream(resource("md4-rollsum.sig")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        rdiff.writeSignatures(rdiff.makeSignatures(new ByteArrayInputStream(resource("old.bin"))), out);
        assertArrayEquals(resource("md4-rollsum.sig"), out.toByteArray());
    }

    @Test
    public void appliesRecordedRdiffDelta() throws Exception
    {
        List<Delta> deltas = new Rdiff().readDeltas(new ByteArrayInputStream(resource("md4-rollsum.delta")));
        assertArrayEquals(resource("new.bin"), Rebuilder.rebuild(resource("old.bin"), deltas));
    }

    @Test
    public void copyOffsetsOverFourGigabytesSurvive() throws Exception
    {
        Rdiff rdiff = new Rdiff();
        List<Delta> deltas = Arrays.<Delta>asList(new Offsets(5000000000L, 0, 700));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        rdiff.writeDeltas(deltas, out);
        assertEquals(deltas, rdiff.readDeltas(new ByteArrayInputStream(out.toByteArray())));
    }

    /** Exchanges files with an installed rdiff, if there is one. */
    @Test
    public void interoperatesWithInstalledRdiff() throws Throwable
    {
        assumeTrue("rdiff is not installed", rdiffInstalled());
        File old = folder.newFile(), neu = folder.newFile(), sig = folder.newFile();
        File delta = folder.newFile(), result = folder.newFile();
        for (int seed = 0; seed < 24; seed++)
        {
            Random random = new Random(seed);
            byte[] oldData = new byte[30000 + random.nextInt(seed % 8 == 0 ? 500000 : 20000)];
            random.nextBytes(oldData);
            byte[] extra = new byte[1 + random.nextInt(300)];
            random.nextBytes(extra);
            int middle = random.nextInt(oldData.length);
            ByteArrayOutputStream changed = new ByteArrayOutputStream();
            changed.write(extra);
            changed.write(oldData, 0, middle);
            changed.write(extra);
            changed.write(oldData, middle, oldData.length - middle);
            Files.write(old.toPath(), oldData);
            Files.write(neu.toPath(), changed.toByteArray());
            String[] mode = seed % 2 == 0 ? new String[0] : new String[] {"-p"};

            // Their signature, our delta, their patch.
            run("rdiff", "-f", "-H", "md4", "-R", "rollsum", "signature", old.getPath(), sig.getPath());
            jarsync(mode, "delta", sig.getPath(), neu.getPath(), delta.getPath());
            assertTrue("our delta reuses blocks " + seed, delta.length() < oldData.length / 2);
            run("rdiff", "-f", "patch", old.getPath(), delta.getPath(), result.getPath());
            assertArrayEquals("their patch " + seed, changed.toByteArray(), Files.readAllBytes(result.toPath()));

            // Our signature, their delta, our patch.
            jarsync(mode, "signature", old.getPath(), sig.getPath());
            run("rdiff", "-f", "delta", sig.getPath(), neu.getPath(), delta.getPath());
            assertTrue("their delta reuses blocks " + seed, delta.length() < oldData.length / 2);
            jarsync(mode, "patch", old.getPath(), delta.getPath(), result.getPath());
            assertArrayEquals("our patch " + seed, changed.toByteArray(), Files.readAllBytes(result.toPath()));
        }
    }

    private static void jarsync(String[] mode, String... args) throws Throwable
    {
        List<String> all = new ArrayList<>(Arrays.asList(mode));
        all.addAll(Arrays.asList(args));
        Rdiff.main(all.toArray(new String[0]));
    }

    private static boolean rdiffInstalled()
    {
        try
        {
            run("rdiff", "--version");
            return true;
        } catch (IOException | InterruptedException e)
        {
            return false;
        }
    }

    private static void run(String... command) throws IOException, InterruptedException
    {
        Process process = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        assertEquals(String.join(" ", command), 0, process.waitFor());
    }
}
