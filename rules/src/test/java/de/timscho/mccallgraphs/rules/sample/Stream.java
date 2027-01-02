package de.timscho.mccallgraphs.rules.sample;

import java.io.IOException;

/** Has methods that declare an exception. */
public final class Stream {
    private Stream() {}

    /**
     * Reads.
     *
     * @throws IOException never
     */
    public static native int read() throws IOException;

    /**
     * Reads and waits.
     *
     * @throws IOException never
     * @throws InterruptedException never
     */
    public static int wait(final int time) throws IOException, InterruptedException {
        Thread.sleep(time);
        return read();
    }

    /** Declares nothing. */
    public static void close() {
        // nothing is open
    }
}
