package de.timscho.mccallgraphs.packer;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Counts and sums up the bytes that pass through it on their way. */
final class Checked extends FilterOutputStream {
    private final MessageDigest digest = sha256();
    private long bytes;

    Checked(final OutputStream out) {
        super(out);
    }

    /** What passed: to be asked for once, at the end. */
    FileFact fact(final String name) {
        return new FileFact(name, this.bytes, HexFormat.of().formatHex(this.digest.digest()));
    }

    /** The size and the checksum of a file as it lies there. */
    static FileFact ofFile(final Path file, final String name) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return of(in, name);
        }
    }

    /** The size and the checksum of all that is left of a stream. */
    static FileFact of(final InputStream in, final String name) throws IOException {
        try (Checked sum = new Checked(OutputStream.nullOutputStream())) {
            in.transferTo(sum);
            return sum.fact(name);
        }
    }

    @Override
    public void write(final int one) throws IOException {
        this.out.write(one);
        this.digest.update((byte) one);
        this.bytes++;
    }

    @Override
    public void write(final byte[] data, final int from, final int size) throws IOException {
        this.out.write(data, from, size);
        this.digest.update(data, from, size);
        this.bytes += size;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
