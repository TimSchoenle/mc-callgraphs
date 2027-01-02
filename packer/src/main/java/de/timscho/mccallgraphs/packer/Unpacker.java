package de.timscho.mccallgraphs.packer;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.tukaani.xz.LZMA2InputStream;
import org.tukaani.xz.XZInputStream;

/**
 * Reads the packed files of a release. It uses a library and not the program xz, as Windows has no such program and a
 * graph is made again on the computer of everybody who uses one.
 */
final class Unpacker {
    /**
     * What the strongest level needs, in KiB. Files of a release are packed with no more. The file itself says how much
     * it needs, so without this limit a planted one could take all the memory there is.
     */
    private static final int MEMORY = LZMA2InputStream.getMemoryUsage(1 << 26);

    private static final int BUFFER = 1 << 16;

    private Unpacker() {}

    /** The content of a packed file. Closing the stream fails if the file is damaged or was not read to its end. */
    static InputStream open(final Path file) throws IOException {
        final InputStream packed = new BufferedInputStream(Files.newInputStream(file), BUFFER);
        try {
            return new Whole(new BufferedInputStream(new XZInputStream(packed, MEMORY), BUFFER));
        } catch (final IOException e) {
            try (packed) {
                throw e;
            }
        }
    }

    /** The checksums are compared only when the end is read, so somebody has to have read it. */
    private static final class Whole extends FilterInputStream {
        private boolean isSettled;

        private Whole(final InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            final boolean wasSettled = this.isSettled;
            this.isSettled = true; // stays so if this fails: the error is known then, and closing adds none
            final int one = this.in.read();
            this.isSettled = wasSettled || one < 0;
            return one;
        }

        @Override
        public int read(final byte[] data, final int from, final int size) throws IOException {
            final boolean wasSettled = this.isSettled;
            this.isSettled = true;
            final int count = this.in.read(data, from, size);
            this.isSettled = wasSettled || count < 0;
            return count;
        }

        @Override
        public void close() throws IOException {
            try (InputStream closed = this.in) {
                if (!this.isSettled) {
                    this.isSettled = true;
                    if (closed.read() >= 0) {
                        throw new IOException("a packed file was not read to its end");
                    }
                }
            }
        }
    }
}
