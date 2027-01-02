package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/** What the start program needs of the run stands in one class, and nothing of the solve itself depends on it. */
class RunAccessUseTest {

    private static final String ACCESS = RunAccess.class.getName().replace('.', '/');

    private static boolean names(final Path file) {
        try {
            return StreamSupport.stream(
                            ClassFile.of().parse(file).constantPool().spliterator(), false)
                    .anyMatch(entry -> entry instanceof ClassEntry named
                            && named.asInternalName().equals(ACCESS));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void onlyTheStartProgramUsesIt() throws IOException, URISyntaxException {
        final Path classes = Path.of(RunAccess.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        final NavigableSet<String> packages = new TreeSet<>();
        try (Stream<Path> files = Files.walk(classes)) {
            files.filter(file -> file.toString().endsWith(".class"))
                    .filter(file -> !file.endsWith("RunAccess.class"))
                    .filter(RunAccessUseTest::names)
                    .forEach(file -> packages.add(
                            classes.relativize(file.getParent()).toString().replace('\\', '/')));
        }
        assertEquals(List.of("de/timscho/mccallgraphs/solve/start"), List.copyOf(packages));
    }
}
