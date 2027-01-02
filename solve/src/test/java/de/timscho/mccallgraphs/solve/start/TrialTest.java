package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A run with settings to try takes them from a file of this repository only, and nobody can take it for a usual run. */
class TrialTest {

    private static final Path MODULE = Path.of("");

    @TempDir
    private Path folder;

    private static Repository usual() throws RefusedException {
        return Repository.of(MODULE, "0.1", Side.CLIENT);
    }

    private static List<String> names() throws IOException {
        try (Stream<Path> files = Files.list(MODULE.resolve("trials"))) {
            return files.map(file -> String.valueOf(file.getFileName()).replace(".tsv", ""))
                    .toList();
        }
    }

    /** As the start does it: the common settings, those of the version, the lists, and then the trial. */
    private static RunProfile profile(final Repository repository) throws IOException, RefusedException {
        final RunProfile profile = RunProfile.read(repository.commonProfile());
        for (final Setting setting : repository.settings()) {
            profile.apply(setting);
        }
        Repository.LISTS.values().forEach(option -> profile.set(option, "a list"));
        for (final Setting setting : repository.trialSettings()) {
            profile.apply(setting);
        }
        return profile;
    }

    @Test
    void eachTrialChangesSomething() throws IOException, RefusedException {
        assertFalse(names().isEmpty());
        for (final String name : names()) {
            assertFalse(
                    profile(usual()).text().equals(profile(usual().with(name)).text()), name);
        }
    }

    @Test
    void theTrialWithoutListsHasNone() throws IOException, RefusedException {
        final RunProfile tried = profile(usual().with("no-container-lists"));
        assertTrue(Repository.LISTS.values().stream().noneMatch(tried.options()::containsKey));
    }

    @Test
    void onlyAFileOfTheRepositoryIsATrial() throws RefusedException {
        final Repository usual = usual();
        for (final String name : List.of("none", "../trials/no-container-lists", "No", "", "a b", "a;b")) {
            assertThrows(RefusedException.class, () -> usual.with(name), name);
        }
    }

    /** What the accepted graph has does not hold for a graph with other settings. */
    @Test
    void aTrialIsNotComparedWithTheAcceptedGraph() throws IOException, RefusedException {
        assertFalse(AcceptedGraph.stored(usual()).isEmpty());
        assertTrue(AcceptedGraph.stored(usual().with("no-container-lists")).isEmpty());
        assertEquals(Optional.empty(), usual().with("no-container-lists").world());
    }

    @Test
    void theCheckMustKnowThatTheRunWasATrial() throws IOException, RefusedException {
        final RunFolder run = new RunFolder(this.folder);
        Files.createDirectories(run.start());
        Files.writeString(run.ended(), "ended well\n");
        Table.write(run.trial(), List.of("no-container-lists"));

        final RefusedException refused = assertThrows(RefusedException.class, () -> RunChecks.run(usual(), run));
        assertEquals(Fault.Kind.USE, refused.faults().getFirst().kind());
    }
}
