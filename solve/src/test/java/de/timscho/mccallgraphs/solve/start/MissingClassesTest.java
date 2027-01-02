package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A class that is named and missing belongs to a library the release does not have, or the run is red. */
class MissingClassesTest {

    private static final String SOLVER = "/pascal/taie/frontend/java/closedworld/ClosedWorldBuilder.class";

    @TempDir
    private Path folder;

    private RunFolder run(final String... asked) throws IOException {
        final RunFolder run = new RunFolder(this.folder);
        Table.write(run.held(), List.of("java.lang.Object", "java.lang.invoke.BoundMethodHandle", "log.core.Logger"));
        Files.write(
                run.log(),
                Stream.of(asked)
                        .map(name ->
                                "WARN - " + MissingClasses.MESSAGE.getFirst() + name + MissingClasses.MESSAGE.getLast())
                        .toList());
        return run;
    }

    @Test
    void aClassOfALibraryTheReleaseLacksIsListed() throws IOException {
        final RunFolder run = this.run("mail.Session", "java.lang.invoke.BoundMethodHandle$Species_F", "mail.Session");
        final RunChecks.Row row = RunChecks.missing(run);

        assertEquals(RunChecks.Verdict.GREEN, row.verdict());
        assertTrue(row.said().startsWith("in no file: 2 classes, SHA-256 "));
        assertEquals(
                List.of("in no file\tjava.lang.invoke.BoundMethodHandle$Species_F", "in no file\tmail.Session"),
                Table.lines(run.missing()));
    }

    @Test
    void aClassThatAFileHasIsRed() throws IOException {
        final RunChecks.Row row = RunChecks.missing(this.run("mail.Session", "log.core.Logger"));
        assertEquals(RunChecks.Verdict.RED, row.verdict());
        assertTrue(row.said().endsWith("of a file of the release: 1"));
        assertFalse(row.toString().contains("Logger"));
    }

    /** The file is there, and this class of it is not: the file is broken, or another one than it should be. */
    @Test
    void aClassWhosePackageAFileHasIsRed() throws IOException {
        final String made = "java.lang.invoke.BoundMethodHandle$Species";
        for (final String name : List.of(
                "log.core.Appender", "java.lang.Strange", made + "_", made + "_X", made + "_F$1", made + "Data_F")) {
            assertEquals(
                    RunChecks.Verdict.RED, RunChecks.missing(this.run(name)).verdict(), name);
        }
    }

    @Test
    void anotherListHasAnotherChecksum() throws IOException {
        final String one = RunChecks.missing(this.run("mail.Session")).said();
        final String other = RunChecks.missing(this.run("mail.Message")).said();
        assertFalse(one.equals(other));
    }

    @Test
    void theNamesComeFromTheJarsAndFromJava() throws IOException {
        final Path jar = this.folder.resolve("program.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (final String name : List.of("a/One.class", "META-INF/versions/21/a/Two.class", "a/picture.bin")) {
                out.putNextEntry(new ZipEntry(name));
                out.closeEntry();
            }
        }
        final Path java = Path.of(System.getProperty("java.home"));
        final List<String> held = MissingClasses.held(new GameFiles(jar, jar, List.of(), java));
        assertTrue(held.containsAll(Set.of("a.One", "a.Two", "java.lang.Object", "java.sql.Connection")));
        assertEquals(2, held.stream().filter(name -> name.startsWith("a.")).count());
    }

    /** Everything in the start goes into the files of the recipe, which hold no names of the game. */
    @Test
    void theListOfAllNamesIsNotInTheStart() {
        final RunFolder run = new RunFolder(this.folder);
        assertFalse(run.held().startsWith(run.start()));
        assertFalse(run.missing().startsWith(run.start()));
    }

    /** With other words in the solver, the check would find no missing class at all. */
    @Test
    void theSolverStillWritesTheseWords() throws IOException {
        try (InputStream in = Objects.requireNonNull(MissingClassesTest.class.getResourceAsStream(SOLVER))) {
            final String text = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.contains(String.join("{}", MissingClasses.MESSAGE)));
        }
    }
}
