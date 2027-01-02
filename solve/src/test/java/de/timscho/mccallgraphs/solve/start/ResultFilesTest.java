package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The lists a run writes are the same bytes on every system: they are compared, and some have checksums of their own. */
class ResultFilesTest {

    @TempDir
    private Path folder;

    @Test
    void theOrderIsTheOneOfTheNamesAndNotOfTheSystemsPaths() throws IOException, RefusedException {
        final RunFolder run = new RunFolder(this.folder);
        for (final String name : List.of("graph/a", "graph/B", "graph/a-b/c", "graph/a/../a.b", "merged/x", "raw2/y")) {
            final Path file = this.folder.resolve(name).normalize();
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, name);
            }
        }
        ResultFiles.write(run);

        final String written = Files.readString(run.result());
        assertFalse(written.contains("\r"));
        assertEquals(
                List.of("graph/B", "graph/a", "graph/a-b/c", "graph/a.b", "merged/x", "raw2/y"),
                Table.read(run.result(), 3).stream().map(List::getFirst).toList());
        assertEquals(List.of(), ResultFiles.faults(run));
    }
}
