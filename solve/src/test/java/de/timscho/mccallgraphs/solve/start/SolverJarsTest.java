package de.timscho.mccallgraphs.solve.start;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.Utf8Entry;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The jars of a solve: no order decides which class is loaded, and nothing of the download is needed. */
class SolverJarsTest {

    private static final String TAIE = "pascal/taie/Main.class";
    private static final String START = "de/timscho/mccallgraphs/solve/start";
    private static final String FETCH = "de/timscho/mccallgraphs/fetch";

    @TempDir
    Path root;

    @Test
    void anotherClassOfTheSameNameIsRefused() throws IOException {
        final Path one = this.jar("one.jar", "a/Type.class", "first");
        final Path two = this.jar("two.jar", "a/Type.class", "second");

        assertThatThrownBy(() -> SolverJars.requireOneMeaning(List.of(one, two)))
                .isInstanceOf(RefusedException.class)
                .hasMessageContaining("a/Type.class")
                .hasMessageContaining("one.jar or two.jar");
    }

    @Test
    void taiesOwnCopyMustComeFirst() throws IOException {
        final Path taie = this.jar("taie.jar", TAIE, "main", "soot/Type.class", "ours");
        final Path soot = this.jar("soot.jar", "soot/Type.class", "theirs");

        assertThatCode(() -> SolverJars.requireOneMeaning(List.of(taie, soot))).doesNotThrowAnyException();
        assertThatThrownBy(() -> SolverJars.requireOneMeaning(List.of(soot, taie)))
                .hasMessageContaining("soot/Type.class");
    }

    @Test
    void theSameClassTwiceAndFilesThatAreNoClassDecideNothing() throws IOException {
        final Path one = this.jar("one.jar", "a/Type.class", "same", "module-info.class", "one", "LICENSE", "one");
        final Path two = this.jar("two.jar", "a/Type.class", "same", "module-info.class", "two", "LICENSE", "two");

        assertThatCode(() -> SolverJars.requireOneMeaning(List.of(one, two))).doesNotThrowAnyException();
    }

    /** So the jar of the download can stay away from the solve: only the start program knows it or the start program. */
    @Test
    void theSolveNamesNeitherTheDownloadNorTheStart() throws IOException, URISyntaxException {
        final Path classes = Path.of(RunAccess.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        try (Stream<Path> walk = Files.walk(classes)) {
            final List<Path> files =
                    walk.filter(file -> file.toString().endsWith(".class")).toList();
            final Path start = classes.resolve(START);

            assertThat(files.stream().filter(file -> !file.startsWith(start)))
                    .as("classes of the solve")
                    .isNotEmpty()
                    .noneMatch(SolverJarsTest::namesStartOrFetch);
            assertThat(files.stream().filter(file -> file.startsWith(start)))
                    .as("the search finds the names where they are")
                    .anyMatch(SolverJarsTest::namesStartOrFetch);
        }
    }

    /** Every text of a class counts, so a name for reflection does, too; with slashes or with dots. */
    private static boolean namesStartOrFetch(final Path file) {
        try {
            return StreamSupport.stream(
                            ClassFile.of().parse(file).constantPool().spliterator(), false)
                    .filter(Utf8Entry.class::isInstance)
                    .map(entry -> ((Utf8Entry) entry).stringValue().replace('.', '/'))
                    .anyMatch(text -> text.contains(START) || text.contains(FETCH));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path jar(final String name, final String... namesAndTexts) throws IOException {
        final Path jar = this.root.resolve(name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int index = 0; index < namesAndTexts.length; index += 2) {
                zip.putNextEntry(new ZipEntry(namesAndTexts[index]));
                zip.write(namesAndTexts[index + 1].getBytes(StandardCharsets.UTF_8));
            }
        }
        return jar;
    }
}
