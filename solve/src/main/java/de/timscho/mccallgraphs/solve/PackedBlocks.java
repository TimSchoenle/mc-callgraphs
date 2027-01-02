package de.timscho.mccallgraphs.solve;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPOutputStream;

/**
 * Packs in blocks of one size, each as a gzip member of its own, on several threads, and writes them in their order. Every gzip reader reads members one behind the other as one file. The
 * blocks do not depend on the threads, so the same content gives the same bytes.
 */
final class PackedBlocks extends OutputStream {
    private static final int BLOCK = 1 << 22;
    private static final int THREADS = 6;
    /** At most so many blocks are held, so that a slow disk does not fill the memory. */
    private final int most;

    private final OutputStream out;
    private final ExecutorService workers;
    private final ArrayDeque<Future<byte[]>> waiting = new ArrayDeque<>();
    private final byte[] block = new byte[BLOCK];
    private int used;
    private boolean isClosed;

    PackedBlocks(final OutputStream out) {
        this(out, THREADS);
    }

    PackedBlocks(final OutputStream out, final int threads) {
        this.out = out;
        this.most = 2 * threads;
        this.workers = Executors.newFixedThreadPool(threads);
    }

    @Override
    public void write(final int one) throws IOException {
        if (this.used == BLOCK) {
            this.pack();
        }
        this.block[this.used++] = (byte) one;
    }

    @Override
    public void write(final byte[] bytes, final int from, final int count) throws IOException {
        for (int at = from, end = from + count; at < end; ) {
            if (this.used == BLOCK) {
                this.pack();
            }
            final int part = Math.min(end - at, BLOCK - this.used);
            System.arraycopy(bytes, at, this.block, this.used, part);
            this.used += part;
            at += part;
        }
    }

    private void pack() throws IOException {
        final byte[] whole = Arrays.copyOf(this.block, this.used);
        this.used = 0;
        this.waiting.add(this.workers.submit(() -> packed(whole)));
        while (this.waiting.size() > this.most) {
            this.writeFirst();
        }
    }

    private static byte[] packed(final byte[] whole) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(whole.length / 8 + 64);
        try (GZIPOutputStream packer = new GZIPOutputStream(bytes, 1 << 16)) {
            packer.write(whole);
        }
        return bytes.toByteArray();
    }

    private void writeFirst() throws IOException {
        try {
            this.out.write(this.waiting.remove().get());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while packing", e);
        } catch (final ExecutionException e) {
            throw new IOException("a block could not be packed", e.getCause());
        }
    }

    @Override
    public void close() throws IOException {
        if (this.isClosed) {
            return;
        }
        this.isClosed = true;
        try (OutputStream last = this.out) {
            if (this.used > 0) {
                this.pack();
            }
            while (!this.waiting.isEmpty()) {
                this.writeFirst();
            }
            last.flush();
        } finally {
            this.workers.shutdownNow();
        }
    }
}
