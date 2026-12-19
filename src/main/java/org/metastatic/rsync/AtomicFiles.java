package org.metastatic.rsync;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.UUID;

/** Replaces files only once their new contents have been completely written. */
final class AtomicFiles {
    interface Writer<T> {
        T write(OutputStream out) throws IOException;
    }

    private AtomicFiles() {
    }

    /**
     * Writes {@code target} through a temporary file beside it.
     *
     * @param permissionsFrom file whose permissions a newly created target takes, or null
     */
    static <T> T write(Path target, Path permissionsFrom, Writer<T> writer) throws IOException {
        boolean exists = Files.exists(target);
        if (exists && !Files.isRegularFile(target)) {
            // Devices and pipes cannot be replaced by renaming.
            try (OutputStream out = Files.newOutputStream(target)) {
                return writer.write(out);
            }
        }
        Path real = exists ? target.toRealPath() : target.toAbsolutePath();
        // Not createTempFile: that would give a new file owner-only permissions.
        Path temp = real.resolveSibling(".jarsync-" + UUID.randomUUID() + ".tmp");
        try {
            T result;
            try (OutputStream out = Files.newOutputStream(Files.createFile(temp))) {
                result = writer.write(out);
            }
            copyPermissions(exists ? real : permissionsFrom, temp);
            try {
                Files.move(temp, real, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, real, StandardCopyOption.REPLACE_EXISTING);
            }
            return result;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void copyPermissions(Path from, Path to) throws IOException {
        if (from == null) {
            return;
        }
        PosixFileAttributeView source = Files.getFileAttributeView(from, PosixFileAttributeView.class);
        PosixFileAttributeView destination = Files.getFileAttributeView(to, PosixFileAttributeView.class);
        if (source != null && destination != null) {
            destination.setPermissions(source.readAttributes().permissions());
        }
    }
}
