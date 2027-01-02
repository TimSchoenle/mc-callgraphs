package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Two results have the same checksums exactly if they say the same, wherever and however they were written. */
class ResultSumsTest {

    private static final String HERE = "# raw 3 calls " + "a".repeat(64) + "\n";
    private static final String THERE = "# raw 3 calls " + "b".repeat(64) + "\n";

    @TempDir
    private Path folder;

    @Test
    void theRunAndThePackingDoNotCount() throws IOException, RefusedException {
        final List<String> here = this.sums("here", HERE + "one\n", Deflater.BEST_SPEED);

        assertEquals(here, this.sums("there", THERE + "one\n", Deflater.BEST_COMPRESSION));
        assertEquals(3, here.size());
        final String shown = "# raw 3 calls\none\n";
        assertEquals("raw2/calls.txt.gz\t" + shown.length() + "\t" + Digests.of(shown), here.getLast());
    }

    @Test
    void everythingElseCounts() throws IOException, RefusedException {
        final List<String> here = this.sums("here", HERE + "one\n", Deflater.BEST_SPEED);

        assertNotEquals(here, this.sums("other", HERE + "two\n", Deflater.BEST_SPEED));
        assertNotEquals(here, this.sums("kind", HERE.replace("calls", "flows") + "one\n", Deflater.BEST_SPEED));
        assertNotEquals(here, this.sums("later", "\n" + HERE + "one\n", Deflater.BEST_SPEED));
    }

    @Test
    void aFileWithoutTheNameOfARunCountsWhole() throws IOException, RefusedException {
        final String text = "x".repeat(1000);

        assertEquals(
                "raw2/calls.txt.gz\t1000\t" + Digests.of(text),
                this.sums("long", text, Deflater.BEST_SPEED).getLast());
        assertEquals(
                "raw2/calls.txt.gz\t0\t" + Digests.of(""),
                this.sums("empty", "", Deflater.BEST_SPEED).getLast());
    }

    /** The lines are public, so a name that could be one of the game stays out of them. */
    @Test
    void aFileWithAnotherNameIsRefused() throws IOException, RefusedException {
        this.sums("here", HERE, Deflater.BEST_SPEED);
        Files.writeString(this.folder.resolve("here/graph/Level.txt"), "");

        assertThrows(RefusedException.class, () -> ResultSums.of(new RunFolder(this.folder.resolve("here"))));
    }

    @Test
    void anEmptyFolderIsRefused() throws IOException, RefusedException {
        this.sums("here", HERE, Deflater.BEST_SPEED);
        Files.delete(this.folder.resolve("here/merged/merged-arrays.txt"));

        assertThrows(RefusedException.class, () -> ResultSums.of(new RunFolder(this.folder.resolve("here"))));
    }

    private List<String> sums(final String name, final String calls, final int level)
            throws IOException, RefusedException {
        final Path run = this.folder.resolve(name);
        Files.writeString(Files.createDirectories(run.resolve("graph")).resolve("0.txt"), "graph");
        Files.writeString(Files.createDirectories(run.resolve("merged")).resolve("merged-arrays.txt"), "merged");
        final Path packed = Files.createDirectories(run.resolve("raw2")).resolve("calls.txt.gz");
        try (OutputStream out = new Packed(Files.newOutputStream(packed), level)) {
            out.write(calls.getBytes(StandardCharsets.UTF_8));
        }
        return ResultSums.of(new RunFolder(run));
    }

    /** Packs with the given effort. */
    private static final class Packed extends GZIPOutputStream {

        private Packed(final OutputStream out, final int level) throws IOException {
            super(out);
            this.def.setLevel(level);
        }
    }
}
