package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.Zones;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The checksum of a library's copy is noted in this repository, so it must not depend on where the computer stands. */
class ArchiveEntriesTest {

    @TempDir
    private Path root;

    @Test
    void theCopyOfALibraryIsTheSameInEveryTimeZone() throws IOException {
        final Path jar = this.root.resolve("library.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("p/A.class"));
            out.write(1);
            out.closeEntry();
        }

        final Map<String, byte[]> copies =
                Zones.inEach(zone -> Files.readAllBytes(MultiReleaseJars.view(jar, 25, this.root.resolve(zone))));

        assertThat(copies.values())
                .hasSize(3)
                .allSatisfy(copy -> assertThat(copy).isEqualTo(copies.get("UTC")));
    }
}
