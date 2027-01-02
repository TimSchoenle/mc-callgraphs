package de.timscho.mccallgraphs.solve.digest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Two solves with one result have one digest, and no small change of a result goes unseen. */
class FlowDigestTest {

    /** What another program, written for the same rules in another language, says about the small solve. */
    private static final String KNOWN = "bbdde69d2a72a45f9a50dc87af2578aa220ec2a158414bf4596df368374b7c70";

    @TempDir
    private Path folder;

    private FlowDigest digest(final List<String> written) throws IOException {
        final Path raw = Files.createTempDirectory(this.folder, "raw");
        SmallSolve.write(raw, written);
        return FlowDigest.of(raw);
    }

    @Test
    void theDigestIsTheOneAnotherProgramMakes() throws IOException {
        final FlowDigest digest = this.digest(SmallSolve.whole(SmallSolve.rows()));
        assertEquals(Map.of(), digest.faults());
        assertEquals(KNOWN, digest.digest());
    }

    @Test
    void theOrderOfTheWorkDoesNotMatter() throws IOException {
        final FlowDigest one = this.digest(SmallSolve.whole(SmallSolve.rows()));
        final FlowDigest other = this.digest(SmallSolve.whole(SmallSolve.rowsOfAnotherOrder()));
        assertEquals(one.lines(), other.lines());
        assertEquals(Map.of(), other.faults());
        assertEquals(one.digest(), other.digest());
    }

    /**
     * Each fault is one a solver could make, and the numbers of rows fit it: so the rows themselves must tell it. An
     * empty second row takes the first one out.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "target|flow PLUGIN p.Plug PARAMETER_PASSING v:0:1:0 v:3:0:0 -|"
                        + "flow PLUGIN p.Plug PARAMETER_PASSING v:0:1:0 v:3:0:1 -",
                "target of a hub|flow HUB_RELAY - PARAMETER_PASSING x:0 v:2:0:0 -|"
                        + "flow HUB_RELAY - PARAMETER_PASSING x:0 v:2:0:1 -",
                "row of a hub is gone|flow HUB_RELAY - RETURN v:2:1:0 x:1 -|",
                "source of a hub is gone|flow HUB_RELAY - PARAMETER_PASSING v:0:1:0 x:0 -|",
                "row is gone|flow PLUGIN p.Plug INSTANCE_LOAD x:3 v:0:3:0 -|",
                "row stands twice|flow PLUGIN p.Plug RETURN v:3:1:0 v:0:4:0 type:a.O|"
                        + "flow PLUGIN p.Plug RETURN v:3:1:0 v:0:4:0 type:a.O;"
                        + "flow PLUGIN p.Plug RETURN v:3:1:0 v:0:4:0 type:a.O",
                "object of a set|set 0 [1,2]|set 0 [1]",
                "row of a list|of flow PLUGIN p.Plug ARRAY_LOAD * v:0:5:0 -|"
                        + "of flow PLUGIN p.Plug ARRAY_LOAD * v:0:5:1 -",
                "set of a put|put CLONE - a:8 1|put CLONE - a:8 0",
                "filter|filter v:0:1:0 v:0:5:0 type:a.O|filter v:0:1:0 v:0:5:0 type:a.P",
            })
    void aPlantedFaultIsFound(final String name, final String row, final String planted) throws IOException {
        final List<String> rows = new ArrayList<>(SmallSolve.rows());
        final int place = rows.indexOf(row);
        assertTrue(place >= 0, name);
        rows.remove(place);
        if (planted != null) {
            rows.addAll(place, List.of(planted.split(";", -1)));
        }
        assertNotEquals(KNOWN, this.digest(SmallSolve.whole(rows)).digest(), name);
    }

    /** The solver divides the code only when it gets too big for one file. */
    @Test
    void theCodeMayHaveOnePartOrMore() throws IOException {
        SmallSolve.write(this.folder, SmallSolve.whole(SmallSolve.rows()));
        SmallSolve.joinCode(this.folder);
        assertEquals(KNOWN, FlowDigest.of(this.folder).digest());
    }

    @Test
    void aMissingPartOfTheCodeIsNoticed() throws IOException {
        SmallSolve.write(this.folder, SmallSolve.whole(SmallSolve.rows()));
        Files.delete(this.folder.resolve("code-2.txt.gz"));
        assertThrows(IOException.class, () -> FlowDigest.of(this.folder));
    }

    /** Hubs are left out of the sums, so only a fault can tell that one lacks a row. */
    @Test
    void aHubThatLacksARowIsAFault() throws IOException {
        final List<String> rows = new ArrayList<>(SmallSolve.rows());
        assertTrue(rows.remove("flow HUB_RELAY - PARAMETER_PASSING x:0 v:2:0:0 -"));
        assertEquals(
                Map.of("a target without its row", 1L),
                this.digest(SmallSolve.whole(rows)).faults());
    }

    @Test
    void aRowLostAfterTheSolveIsAFault() throws IOException {
        final List<String> written = new ArrayList<>(SmallSolve.whole(SmallSolve.rows()));
        assertTrue(written.remove("fields a.O#f v:0:1:0"));
        assertEquals(
                Map.of(
                        "a kind with another number of rows than its row `sum` says", 1L,
                        "another number of rows than the last line says", 1L),
                this.digest(written).faults());
    }

    @Test
    void aFileThatIsNotWholeHasNoDigest() {
        final List<String> written = SmallSolve.whole(SmallSolve.rows());
        assertThrows(IOException.class, () -> this.digest(written.subList(0, written.size() - 1)));
    }

    @Test
    void anUnknownRowHasNoDigest() {
        final List<String> rows = new ArrayList<>(SmallSolve.rows());
        rows.add("news v:0:1:0");
        assertThrows(IOException.class, () -> this.digest(SmallSolve.whole(rows)));
    }
}
