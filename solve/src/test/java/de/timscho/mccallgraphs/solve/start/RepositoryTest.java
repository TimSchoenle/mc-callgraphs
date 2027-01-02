package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A list of containers is only used if it is the one whose checksum stands beside it. */
class RepositoryTest {

    private static final String LINE = "java/A#m()V\t1\tjava/util/HashMap\n";

    @TempDir
    private Path module;

    private Path version;

    @BeforeEach
    void writeAVersion() throws IOException {
        this.version = Files.createDirectories(this.module.resolve("versions/1.0"));
        Files.writeString(this.version.resolve("container-owners.txt"), LINE);
        Files.writeString(this.version.resolve("lists.tsv"), "container-owners.txt\t" + Digests.of(LINE) + "\n");
    }

    private String list(final String name) throws IOException, RefusedException {
        return Repository.of(this.module, "1.0", Side.CLIENT).list(name);
    }

    @Test
    void theListWithItsChecksumIsRead() throws IOException, RefusedException {
        assertEquals(LINE, this.list("container-owners"));
    }

    @Test
    void aChangedLineIsRefused() throws IOException {
        Files.writeString(this.version.resolve("container-owners.txt"), LINE.replace("\t1\t", "\t2\t"));
        assertThrows(RefusedException.class, () -> this.list("container-owners"));
    }

    @Test
    void aListWithoutAChecksumIsRefused() throws IOException {
        Files.writeString(this.version.resolve("shared-containers.txt"), LINE);
        assertThrows(RefusedException.class, () -> this.list("shared-containers"));
    }

    @Test
    void aVersionWithoutAFolderIsRefused() {
        assertThrows(RefusedException.class, () -> Repository.of(this.module, "2.0", Side.CLIENT));
        assertThrows(RefusedException.class, () -> Repository.of(this.module, "../1.0", Side.CLIENT));
    }
}
