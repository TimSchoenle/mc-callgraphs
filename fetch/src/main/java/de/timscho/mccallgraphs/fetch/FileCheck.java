package de.timscho.mccallgraphs.fetch;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/** Compares the content of a file with what its list says. */
final class FileCheck {

    private static final int BUFFER = 1 << 16;

    private FileCheck() {}

    /** Whether the file is there and is the wanted one. */
    static boolean isRight(final Path file, final WantedFile wanted) throws IOException {
        try {
            if (Files.size(file) != wanted.size()) {
                return false;
            }
            try (InputStream in = Files.newInputStream(file)) {
                return copy(in, OutputStream.nullOutputStream(), wanted).isEmpty();
            }
        } catch (final NoSuchFileException e) {
            return false;
        }
    }

    /**
     * Copies a stream and checks it on the way. It stops as soon as more than the wanted size has come.
     *
     * @return what is wrong with the content, or empty
     */
    static Optional<String> copy(final InputStream in, final OutputStream out, final WantedFile wanted)
            throws IOException {
        final List<MessageDigest> digests = new ArrayList<>();
        for (final Checksum checksum : wanted.checksums()) {
            digests.add(checksum.algorithm().digest());
        }
        final byte[] buffer = new byte[BUFFER];
        long size = 0;
        for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
            size += read;
            if (size > wanted.size()) {
                return Optional.of("is longer than the " + wanted.size() + " bytes its list says");
            }
            for (final MessageDigest digest : digests) {
                digest.update(buffer, 0, read);
            }
            out.write(buffer, 0, read);
        }
        if (size != wanted.size()) {
            return Optional.of("has " + size + " bytes, its list says " + wanted.size());
        }
        for (int index = 0; index < digests.size(); index++) {
            final Checksum checksum = wanted.checksums().get(index);
            final String held = HexFormat.of().formatHex(digests.get(index).digest());
            if (!held.equals(checksum.value())) {
                return Optional.of("has the checksum " + held + ", its list says " + checksum);
            }
        }
        return Optional.empty();
    }
}
