package de.timscho.mccallgraphs.checks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XzProgramTest {

    @TempDir
    private Path folder;

    @Test
    void takesTheFirstFolderThatHasTheProgram() throws IOException {
        final Path first = this.program("first");
        final Path second = this.program("second");
        final String empty = this.folder.toString();

        assertThat(XzProgram.find(path(empty, folderOf(first), folderOf(second)), "program.exe"))
                .isEqualTo(first);
        assertThat(XzProgram.find(path(empty, '"' + folderOf(second) + '"'), "program.exe"))
                .isEqualTo(second);
    }

    /** An empty or relative entry means the folder somebody works in, which may hold a file with this name. */
    @Test
    void neverTakesTheCurrentFolder() throws IOException {
        final Path planted = Files.createTempFile(Path.of(""), "planted", ".exe");
        try {
            assertThat(planted.toFile().setExecutable(true)).isTrue();
            final String name = String.valueOf(planted.getFileName());
            assertThatIOException().isThrownBy(() -> XzProgram.find(path("", ".", "./"), name));
        } finally {
            Files.delete(planted);
        }
    }

    @Test
    void findsTheOneOfThisMachine() throws IOException {
        assertThat(XzProgram.find()).isAbsolute().isRegularFile();
    }

    private Path program(final String name) throws IOException {
        final Path program = Files.createFile(
                Files.createDirectory(this.folder.resolve(name)).resolve("program.exe"));
        assertThat(program.toFile().setExecutable(true)).isTrue();
        return program;
    }

    private static String folderOf(final Path program) {
        return String.valueOf(program.getParent());
    }

    private static String path(final String... folders) {
        return String.join(File.pathSeparator, folders);
    }
}
