package org.metastatic.rsync.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.metastatic.rsync.*;

/** One test for each bug fixed while modernizing. */
public class RegressionTest
{
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static Configuration config(int blockLength) throws Exception
    {
        return Configuration.Builder.create().strongSum(MessageDigest.getInstance("MD5"))
                .blockLength(blockLength).build();
    }

    private static byte[] random(int length, long seed)
    {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static byte[] shifted(byte[] data)
    {
        byte[] result = new byte[data.length + 10];
        System.arraycopy(data, 0, result, 10, data.length);
        return result;
    }

    private static InputStream trickle(byte[] data, final int max)
    {
        return new FilterInputStream(new ByteArrayInputStream(data))
        {
            @Override
            public int read(byte[] b, int off, int len) throws IOException
            {
                return super.read(b, off, Math.min(len, max));
            }
        };
    }

    private File file(byte[] data) throws IOException
    {
        File f = folder.newFile();
        Files.write(f.toPath(), data);
        return f;
    }

    @Test
    public void rebuildFromFileToStream() throws Exception
    {
        byte[] old = random(20000, 1), neu = shifted(old);
        Configuration c = config(700);
        List<Delta> deltas = new Matcher(c).hashSearch(new Generator(c).generateSums(old), neu);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Rebuilder.rebuild(out, file(old), deltas);
        assertArrayEquals(neu, out.toByteArray());
    }

    @Test
    public void signaturesDoNotDependOnReadSizes() throws Exception
    {
        byte[] data = random(100000, 2);
        Generator generator = new Generator(config(700));
        assertEquals(generator.generateSums(data), generator.generateSums(trickle(data, 1000)));
        assertEquals(generator.generateSums(data), generator.generateSums(file(data)));
    }

    @Test
    public void emptyInputHasNoSignatures() throws Exception
    {
        Generator generator = new Generator(config(700));
        assertEquals(new ArrayList<ChecksumLocation>(), generator.generateSums(new ByteArrayInputStream(new byte[0])));
        assertEquals(new ArrayList<ChecksumLocation>(), generator.generateSums(file(new byte[0])));
    }

    @Test
    public void blockLongerThanChunkSize() throws Exception
    {
        byte[] old = random(200000, 3), neu = shifted(old);
        Configuration c = config(40000);
        List<Delta> deltas = new Matcher(c).hashSearch(new Generator(c).generateSums(old), neu);
        assertArrayEquals(neu, Rebuilder.rebuild(old, deltas));
    }

    @Test
    public void dataBlockFromPartOfAnArray()
    {
        DataBlock block = new DataBlock(0, new byte[] {1, 2, 3, 4}, 1, 2);
        assertArrayEquals(new byte[] {2, 3}, block.getData());
    }

    @Test
    public void rdiffRoundTripInBothModes() throws Throwable
    {
        byte[] old = random(100000, 4), neu = shifted(old);
        for (String[] mode : new String[][] {{}, {"-p"}})
        {
            String basis = file(old).getPath(), target = file(neu).getPath();
            String sig = folder.newFile().getPath(), delta = folder.newFile().getPath();
            File out = folder.newFile();
            rdiff(mode, "signature", basis, sig);
            rdiff(mode, "delta", sig, target, delta);
            rdiff(mode, "patch", basis, delta, out.getPath());
            assertArrayEquals(neu, Files.readAllBytes(out.toPath()));
        }
    }

    private static void rdiff(String[] mode, String... args) throws Throwable
    {
        List<String> all = new ArrayList<String>(Arrays.asList(mode));
        all.addAll(Arrays.asList(args));
        Rdiff.main(all.toArray(new String[0]));
    }

    @Test
    public void mappedRebuilderCanSeekBackwards() throws Exception
    {
        byte[] old = random(100000, 5);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        MappedRebuilderStream rebuilder = new MappedRebuilderStream(10000, 0);
        rebuilder.setBasisFile(file(old));
        rebuilder.addListener(new RebuilderListener()
        {
            public void update(RebuilderEvent event)
            {
                out.write(event.getData(), 0, event.getData().length);
            }
        });
        rebuilder.update(new Offsets(90000, 0, 700));
        rebuilder.update(new Offsets(0, 700, 700));
        byte[] expected = new byte[1400];
        System.arraycopy(old, 90000, expected, 0, 700);
        System.arraycopy(old, 0, expected, 700, 700);
        assertArrayEquals(expected, out.toByteArray());
    }

    @Test
    public void inPlaceRebuildWithContainedRead() throws Exception
    {
        // The first copy overwrites everything the second one needs to read.
        byte[] old = random(400, 6);
        List<Delta> deltas = Arrays.<Delta>asList(new Offsets(200, 0, 100), new Offsets(10, 100, 20));
        File f = file(old);
        Rebuilder.rebuildFileInPlace(f, deltas);
        byte[] expected = new byte[120];
        System.arraycopy(old, 200, expected, 0, 100);
        System.arraycopy(old, 10, expected, 100, 20);
        assertArrayEquals(expected, Files.readAllBytes(f.toPath()));
    }

    @Test
    public void strongSumIsOnlyComputedForWeakSumMatches() throws Exception
    {
        final int[] digests = {0};
        final MessageDigest md5 = MessageDigest.getInstance("MD5");
        MessageDigest counting = new MessageDigest("MD5")
        {
            @Override protected void engineUpdate(byte input) { md5.update(input); }
            @Override protected void engineUpdate(byte[] b, int off, int len) { md5.update(b, off, len); }
            @Override protected byte[] engineDigest() { digests[0]++; return md5.digest(); }
            @Override protected void engineReset() { md5.reset(); }
            @Override protected int engineGetDigestLength() { return 16; }
        };
        Configuration c = Configuration.Builder.create().strongSum(counting).blockLength(100).build();
        List<ChecksumLocation> sums = new Generator(c).generateSums(random(1000000, 10));
        digests[0] = 0;
        new Matcher(c).hashSearch(sums, random(100000, 11));
        // Unrelated data: all 32 bits of the weak sum should almost never match.
        assertTrue(digests[0] + " strong sums computed", digests[0] < 100);
    }

    @Test
    public void inPlaceRebuildOfManyDependentBlocks() throws Exception
    {
        // Each copy overwrites what the next one reads: one long dependency chain.
        int blocks = 100000, length = 16;
        byte[] old = random(blocks * length, 12);
        byte[] expected = new byte[old.length + length];
        System.arraycopy(old, 0, expected, length, old.length);
        List<Delta> deltas = new ArrayList<Delta>();
        deltas.add(new DataBlock(0, new byte[length]));
        for (int i = 0; i < blocks; i++)
        {
            deltas.add(new Offsets((long) i * length, (long) (i + 1) * length, length));
        }
        File f = file(old);
        Rebuilder.rebuildFileInPlace(f, deltas);
        assertArrayEquals(expected, Files.readAllBytes(f.toPath()));
    }

    @Test
    public void matcherStreamCanBeReused() throws Exception
    {
        byte[] old = random(20000, 13), neu = shifted(old);
        Configuration c = config(700);
        final List<Delta> deltas = new ArrayList<Delta>();
        MatcherStream matcher = new MatcherStream(c);
        matcher.addListener(new MatcherListener()
        {
            public void update(MatcherEvent event)
            {
                deltas.add(event.getDelta());
            }
        });
        matcher.setChecksums(new Generator(c).generateSums(old));

        // After doFinal(), and after abandoning a stream part way with reset().
        for (int pass = 0; pass < 3; pass++)
        {
            deltas.clear();
            matcher.update(neu);
            matcher.doFinal();
            assertTrue("no blocks reused on pass " + pass, deltas.toString().contains("Offsets"));
            assertArrayEquals(neu, Rebuilder.rebuild(old, deltas));
            matcher.update(neu, 0, 1000);
            matcher.reset();
        }

        // New checksums replace the old ones.
        matcher.setChecksums(null);
        deltas.clear();
        matcher.update(neu);
        matcher.doFinal();
        assertFalse(deltas.toString().contains("Offsets"));
    }

    @Test
    public void decodersCanBeInstantiated() throws Exception
    {
        System.setProperty(ChecksumDecoder.PROPERTY + "test", Sums.class.getName());
        System.setProperty(DeltaDecoder.PROPERTY + "test", Deltas.class.getName());
        InputStream in = new ByteArrayInputStream(new byte[0]);
        assertNull(ChecksumDecoder.getInstance("test", config(700), in).read());
        assertNull(DeltaDecoder.getInstance("test", config(700), in).read());
    }

    public static class Sums extends ChecksumDecoder
    {
        public Sums(Configuration c, InputStream in) { super(c, in); }
        @Override public ChecksumPair read() { return null; }
    }

    public static class Deltas extends DeltaDecoder
    {
        public Deltas(Configuration c, InputStream in) { super(c, in); }
        @Override public Delta read() { return null; }
    }

    @Test
    public void rdiffParsingSurvivesShortReads() throws Exception
    {
        byte[] old = random(20000, 8), neu = random(20000, 9);
        Rdiff rdiff = new Rdiff();
        List<ChecksumLocation> sums = rdiff.makeSignatures(new ByteArrayInputStream(old));
        ByteArrayOutputStream sigs = new ByteArrayOutputStream();
        rdiff.writeSignatures(sums, sigs);
        assertEquals(sums.size(), rdiff.readSignatures(trickle(sigs.toByteArray(), 3)).size());
        ByteArrayOutputStream deltas = new ByteArrayOutputStream();
        rdiff.writeDeltas(rdiff.makeDeltas(sums, new ByteArrayInputStream(neu)), deltas);
        assertArrayEquals(neu, Rebuilder.rebuild(old, rdiff.readDeltas(trickle(deltas.toByteArray(), 1000))));
    }

    @Test
    public void rebuildFileReplacesLongerOutput() throws Exception
    {
        File out = file(new byte[500]);
        Rebuilder.rebuildFile(file(new byte[] {1, 2, 3}), out, Arrays.<Delta>asList(new Offsets(0, 0, 3)));
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(out.toPath()));
    }

    @Test
    public void removingAndComparingUnknownThings() throws Exception
    {
        assertNull(new TwoKeyMap<Long>().remove(new ChecksumPair(1, new byte[16])));
        TwoKeyMap<Long> map = new TwoKeyMap<Long>();
        map.put(new ChecksumPair(1, new byte[16]), 1L);
        assertNull(map.remove(new ChecksumPair(1, new byte[] {1})));
        assertFalse(new Checksum32().equals("x"));
        assertFalse(new Offsets(0, 0, 1).equals(null));
        assertFalse(new DataBlock(0, new byte[1]).equals("x"));
    }
}
