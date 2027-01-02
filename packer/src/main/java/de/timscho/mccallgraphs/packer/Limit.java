package de.timscho.mccallgraphs.packer;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Streams that end with an exception when more bytes come than may. A damaged or planted file of a few bytes can unpack
 * to more than a disk or the memory holds, so this is asked while it is read and not afterwards.
 */
final class Limit {
    /** No row of a graph is longer; the longest one known has about a quarter of it. */
    static final int ROW = 1 << 25;

    /** For a file whose size the list of contents does not name. Those of a graph have less than a hundredth of it. */
    static final long UNLISTED = 1L << 27;

    /** A published file is hardly larger than the stored one, but a small one can be: its marks are longer than names. */
    private static final long SMALL = 1L << 20;

    private static final int TIMES = 4;

    private Limit() {}

    /** How many bytes a published file may have whose stored form has this size. */
    static long published(final long stored) {
        return stored > (Long.MAX_VALUE - SMALL) / TIMES ? Long.MAX_VALUE : stored * TIMES + SMALL;
    }

    /** Hands on at most this many bytes. */
    static InputStream of(final InputStream in, final long bytes) {
        return new Input(in, bytes);
    }

    /** Takes at most this many bytes. */
    static OutputStream of(final OutputStream out, final long bytes) {
        return new Output(out, bytes);
    }

    /** More bytes came than may. */
    static final class PassedException extends IOException {
        private static final long serialVersionUID = 1L;

        PassedException() {
            super("more bytes than there may be");
        }
    }

    private static final class Input extends FilterInputStream {
        private long left;

        private Input(final InputStream in, final long bytes) {
            super(in);
            this.left = bytes;
        }

        @Override
        public int read() throws IOException {
            final int one = this.in.read();
            this.take(one < 0 ? 0 : 1);
            return one;
        }

        @Override
        public int read(final byte[] data, final int from, final int size) throws IOException {
            final int count = this.in.read(data, from, size);
            this.take(Math.max(0, count));
            return count;
        }

        private void take(final int count) throws PassedException {
            this.left -= count;
            if (this.left < 0) {
                throw new PassedException();
            }
        }
    }

    private static final class Output extends FilterOutputStream {
        private long left;

        private Output(final OutputStream out, final long bytes) {
            super(out);
            this.left = bytes;
        }

        @Override
        public void write(final int one) throws IOException {
            this.take(1);
            this.out.write(one);
        }

        @Override
        public void write(final byte[] data, final int from, final int size) throws IOException {
            this.take(size);
            this.out.write(data, from, size);
        }

        private void take(final int count) throws PassedException {
            if (count > this.left) {
                throw new PassedException();
            }
            this.left -= count;
        }
    }
}
