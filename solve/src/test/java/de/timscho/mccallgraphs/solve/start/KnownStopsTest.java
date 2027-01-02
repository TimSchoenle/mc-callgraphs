package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** An option that switches itself off makes a run red; only the example may expect some. */
class KnownStopsTest {

    @Test
    void oneMoreAndOneLessAreBothSeen() {
        assertEquals(Set.of(), RunChecks.differing(List.of("a", "b"), List.of("b", "a")));
        assertEquals(Set.of("c"), RunChecks.differing(List.of("a", "c"), List.of("a")));
        assertEquals(Set.of("missing: b"), RunChecks.differing(List.of("a"), List.of("a", "b")));
    }

    @Test
    void noVersionOfTheGameExpectsAny() throws IOException {
        try (Stream<Path> versions = Files.list(Path.of("versions"))) {
            assertEquals(
                    List.of("0.1"),
                    versions.filter(version -> Files.exists(version.resolve(RunChecks.KNOWN_STOPS)))
                            .map(version -> version.getFileName().toString())
                            .toList());
        }
    }
}
