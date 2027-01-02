package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The solver reads the runtime's classes with the reader of the Java it runs on. */
class SolverRuntimeTest {

    @Test
    void theReaderOfTheRunningJavaReplacesAnyOther(@TempDir final Path runtime) throws IOException {
        final Path reader = Files.createDirectories(runtime.resolve("lib")).resolve("jrt-fs.jar");
        Files.writeString(reader, "the one of the runtime");
        SolverRuntime.putReader(runtime);
        assertEquals(-1, Files.mismatch(Path.of(System.getProperty("java.home"), "lib", "jrt-fs.jar"), reader));
    }
}
