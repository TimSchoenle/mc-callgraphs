package de.timscho.mccallgraphs.finish;

import de.timscho.mccallgraphs.packer.FileFact;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Sizes and checksums of files. */
final class Sums {
    private static final int BUFFER = 1 << 16;

    private Sums() {}

    /** What a file holds as it is read, for its checksum without a second reading. */
    static final class Summed extends DigestInputStream {
        private Summed(final InputStream in) {
            super(in, sha256());
        }

        /** The checksum of the whole file, also of what nobody has read yet. */
        String toEnd() throws IOException {
            this.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(this.getMessageDigest().digest());
        }
    }

    static Summed open(final Path file) throws IOException {
        return new Summed(Files.newInputStream(file));
    }

    static String of(final Path file) throws IOException {
        try (Summed in = open(file)) {
            return in.toEnd();
        }
    }

    /** A file under a name of its own. */
    static FileFact fact(final Path file, final String name) throws IOException {
        return new FileFact(name, Files.size(file), of(file));
    }

    /** Copies a file; the answer tells of the bytes that were read. */
    static FileFact copy(final Path source, final Path target) throws IOException {
        final MessageDigest digest = sha256();
        long bytes = 0;
        try (InputStream in = Files.newInputStream(source);
                OutputStream out = Files.newOutputStream(target)) {
            final byte[] data = new byte[BUFFER];
            for (int read = in.read(data); read >= 0; read = in.read(data)) {
                out.write(data, 0, read);
                digest.update(data, 0, read);
                bytes += read;
            }
        }
        return new FileFact(
                String.valueOf(source.getFileName()), bytes, HexFormat.of().formatHex(digest.digest()));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
