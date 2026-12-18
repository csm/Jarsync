package org.metastatic.rsync.cli;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.metastatic.rsync.DeltaStats;
import org.metastatic.rsync.Rsync;
import org.metastatic.rsync.Signature;
import org.metastatic.rsync.SignatureOptions;
import org.metastatic.rsync.StrongHash;
import org.metastatic.rsync.WeakHash;

/** A command line tool with the same commands and main options as librsync's {@code rdiff}. */
public final class Rdiff {
    private static final String USAGE = """
            Usage: rdiff [OPTIONS] signature [BASIS [SIGNATURE]]
                   rdiff [OPTIONS] delta SIGNATURE [NEWFILE [DELTA]]
                   rdiff [OPTIONS] patch BASIS [DELTA [NEWFILE]]
            A missing file name, or "-", means standard input or output.

              -b, --block-size=BYTES  signature block size, 0 (default) for automatic
              -S, --sum-size=BYTES    strong sum length, 0 (default) for the maximum
              -H, --hash=ALG          blake2 (default) or md4
              -R, --rollsum=ALG       rabinkarp (default) or rollsum
              -f, --force             overwrite existing files
              -s, --statistics        report delta statistics
              -h, --help              show this message
            """;

    private final InputStream stdin;
    private final PrintStream stdout;
    private final PrintStream stderr;
    private final List<String> arguments = new ArrayList<>();
    private SignatureOptions options = SignatureOptions.defaults();
    private boolean force;
    private boolean statistics;
    private boolean help;

    private Rdiff(InputStream stdin, PrintStream stdout, PrintStream stderr) {
        this.stdin = stdin;
        this.stdout = stdout;
        this.stderr = stderr;
    }

    /**
     * Runs the tool and exits.
     *
     * @param args command line arguments
     */
    public static void main(String[] args) {
        System.exit(run(args, System.in, System.out, System.err));
    }

    /** Runs the tool, returning the exit status. */
    static int run(String[] args, InputStream stdin, PrintStream stdout, PrintStream stderr) {
        try {
            Rdiff rdiff = new Rdiff(stdin, stdout, stderr);
            rdiff.parse(args);
            rdiff.execute();
            return 0;
        } catch (IllegalArgumentException e) {
            stderr.println("rdiff: " + e.getMessage());
            stderr.print(USAGE);
            return 1;
        } catch (IOException e) {
            stderr.println("rdiff: " + e);
            return 1;
        }
    }

    private void parse(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("-") || !arg.startsWith("-")) {
                arguments.add(arg);
                continue;
            }
            String name = arg;
            String value = null;
            int equals = arg.indexOf('=');
            if (arg.startsWith("--") && equals > 0) {
                name = arg.substring(0, equals);
                value = arg.substring(equals + 1);
            }
            switch (name) {
                case "-f", "--force" -> force = true;
                case "-s", "--statistics" -> statistics = true;
                case "-h", "--help" -> help = true;
                case "-b", "--block-size", "-S", "--sum-size", "-H", "--hash", "-R", "--rollsum" -> {
                    if (value == null) {
                        if (++i == args.length) {
                            throw new IllegalArgumentException(name + " needs a value");
                        }
                        value = args[i];
                    }
                    set(name, value);
                }
                default -> throw new IllegalArgumentException("unknown option " + arg);
            }
        }
    }

    private void set(String name, String value) {
        switch (name) {
            case "-b", "--block-size" -> options = options.withBlockLength(Integer.parseInt(value));
            case "-S", "--sum-size" -> options = options.withStrongLength(Integer.parseInt(value));
            case "-H", "--hash" -> options = options.withStrongHash(switch (value.toLowerCase(Locale.ROOT)) {
                case "blake2" -> StrongHash.BLAKE2B;
                case "md4" -> StrongHash.MD4;
                default -> throw new IllegalArgumentException("unknown hash " + value);
            });
            default -> options = options.withWeakHash(WeakHash.valueOf(value.toUpperCase(Locale.ROOT)));
        }
    }

    private void execute() throws IOException {
        if (help) {
            stdout.print(USAGE);
            return;
        }
        String command = arguments.isEmpty() ? "" : arguments.get(0);
        switch (command) {
            case "signature" -> signature();
            case "delta" -> delta();
            case "patch" -> patch();
            default -> throw new IllegalArgumentException("expected signature, delta or patch");
        }
    }

    private void signature() throws IOException {
        checkCount(1, 3);
        Path basis = path(1);
        Path output = output(2);
        Signature signature = basis == null ? Rsync.signature(stdin, options) : Rsync.signature(basis, options);
        if (output == null) {
            BufferedOutputStream out = new BufferedOutputStream(stdout);
            signature.write(out);
            out.flush();
            checkStdout();
        } else {
            signature.write(output);
        }
    }

    private void delta() throws IOException {
        checkCount(2, 4);
        Path signatureFile = path(1);
        Path newFile = path(2);
        Path output = output(3);
        Signature signature = signatureFile == null ? Signature.read(stdin) : Signature.read(signatureFile);
        DeltaStats stats;
        try (InputStream in = newFile == null ? null : Files.newInputStream(newFile)) {
            InputStream source = in == null ? stdin : in;
            stats = output == null ? Rsync.delta(signature, source, stdout) : Rsync.delta(signature, source, output);
        }
        checkStdout();
        if (statistics) {
            stderr.println("rdiff: " + stats.literalBytes() + " literal bytes, "
                    + stats.copiedBytes() + " copied bytes");
        }
    }

    private void patch() throws IOException {
        checkCount(2, 4);
        Path basis = path(1);
        if (basis == null) {
            throw new IllegalArgumentException("the basis must be a file");
        }
        Path delta = path(2);
        Path output = output(3);
        try (InputStream file = delta == null ? null : Files.newInputStream(delta)) {
            InputStream in = new BufferedInputStream(file == null ? stdin : file);
            if (output != null) {
                Rsync.patch(basis, in, output);
                return;
            }
            try (FileChannel channel = FileChannel.open(basis)) {
                Rsync.patch(channel, in, stdout);
            }
        }
        checkStdout();
    }

    /** PrintStream swallows write errors, so ask for them. */
    private void checkStdout() throws IOException {
        if (stdout.checkError()) {
            throw new IOException("error writing to standard output");
        }
    }

    private void checkCount(int min, int max) {
        if (arguments.size() < min || arguments.size() > max) {
            throw new IllegalArgumentException("wrong number of arguments for " + arguments.get(0));
        }
    }

    private Path path(int index) {
        return index < arguments.size() && !arguments.get(index).equals("-")
                ? Path.of(arguments.get(index)) : null;
    }

    private Path output(int index) {
        Path path = path(index);
        if (path != null && !force && Files.isRegularFile(path)) {
            throw new IllegalArgumentException(path + " exists; use -f to overwrite it");
        }
        return path;
    }
}
