package de.timscho.mccallgraphs.packer;

import de.timscho.mccallgraphs.checks.XzProgram;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The program xz, which packs the files of a release. Each file is one process with one thread: at the levels used here
 * it needs about 700 MB, and a file packed by several threads is larger.
 */
final class Xz {
    /** The strongest level, for the files of a graph. */
    static final String STRONGEST = "-9e";

    /**
     * For the flows, with several gigabytes of content. The strongest level would take about four hours for them,
     * an estimate. A lower one saves no time: level 6 takes as long and gives a file larger by a seventh.
     */
    static final String FLOWS = "-9";

    private static final int BUFFER = 1 << 16;

    private Xz() {}

    /** Refuses before any work if the program is missing. */
    static void requirePresent() throws PackException {
        try {
            final Process version = program("--version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            requireGood(version);
        } catch (final IOException e) {
            throw new PackException(PackException.Code.MISSING_PROGRAM, "xz does not run on this machine", e);
        }
    }

    /** What is written goes packed into the file, which is whole once the stream was closed without an exception. */
    static OutputStream pack(final Path file, final String level) throws IOException {
        final Process xz = program("--format=xz", level, "-T1", "-c")
                .redirectOutput(file.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        return new BufferedOutputStream(xz.getOutputStream(), BUFFER) {
            private boolean isClosed;

            @Override
            public void close() throws IOException {
                if (!this.isClosed) {
                    this.isClosed = true;
                    super.close();
                    requireGood(xz);
                }
            }
        };
    }

    /** The content of a packed file. Closing the stream fails if the file is damaged or was not read to its end. */
    static InputStream unpack(final Path file) throws IOException {
        final Process xz = program("--format=xz", "-dc")
                .redirectInput(file.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        return new BufferedInputStream(xz.getInputStream(), BUFFER) {
            private boolean isClosed;

            @Override
            public void close() throws IOException {
                if (!this.isClosed) {
                    this.isClosed = true;
                    super.close();
                    requireGood(xz);
                }
            }
        };
    }

    /** The program without the options a machine may have set for it: a level or the handling of what follows. */
    private static ProcessBuilder program(final String... arguments) throws IOException {
        final List<String> command = new ArrayList<>(List.of(XzProgram.find().toString()));
        command.addAll(List.of(arguments));
        final ProcessBuilder program = new ProcessBuilder(command);
        program.environment().keySet().removeAll(Set.of("XZ_OPT", "XZ_DEFAULTS"));
        return program;
    }

    private static void requireGood(final Process xz) throws IOException {
        try {
            if (xz.waitFor() != 0) {
                throw new IOException("xz ended with an error");
            }
        } catch (final InterruptedException e) {
            xz.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("stopped while xz was at work", e);
        }
    }
}
