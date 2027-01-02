package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.timscho.mccallgraphs.solve.digest.SmallSolve;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Everybody can read the console of a run, so a fault stands in a file and only its number on the console. */
class SolveCommandTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    @TempDir
    private Path folder;

    private int run(final String... words) throws InterruptedException {
        final PrintStream stream = new PrintStream(this.out, true, StandardCharsets.UTF_8);
        return new SolveCommand(this.folder.resolve("solve"), new PublicLog(stream)).run(List.of(words));
    }

    private String said() {
        return this.out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void wrongUseHasACodeOfItsOwn() throws InterruptedException {
        assertEquals(SolveCommand.WRONG_USE, this.run());
        assertEquals(SolveCommand.WRONG_USE, this.run("sing", "1.0", "client", "x"));
        assertTrue(this.said().lines().allMatch(line -> line.startsWith("public: ")));
    }

    @Test
    void aFaultStandsInAFileAndNotOnTheConsole() throws IOException, InterruptedException {
        final Path version = Files.createDirectories(this.folder.resolve("solve/versions/1.0"));
        Files.writeString(version.resolve("inputs.tsv"), "client\tsecret/Name\n");
        final Path run = this.folder.resolve("run");
        assertEquals(SolveCommand.RED, this.run("inputs", "1.0", "client", run.toString()));
        assertEquals(
                List.of(
                        "public: inputs: 1 x a table of this repository has a wrong row",
                        "public: inputs: RED, 1 faults, see faults.txt in the run's folder"),
                this.said().lines().toList());
        assertFalse(this.said().contains("secret"));
        assertTrue(Files.readString(run.resolve("faults.txt")).contains("secret/Name"));
    }

    /** A list that names a class of another version: everybody may read the kind and the number, nobody the class. */
    @Test
    void thePublicLogSaysOfWhatKindTheFaultsAre() {
        assertEquals(
                List.of(
                        "2 x a list names a class that this version does not have",
                        "1 x a library has another checksum than noted"),
                Fault.counts(List.of(
                        new Fault(Fault.Kind.LIST_CLASS, "no class secret/Name"),
                        new Fault(Fault.Kind.NOTE_CHECKSUM, "secret.jar"),
                        new Fault(Fault.Kind.LIST_CLASS, "no class secret/Other"))));
    }

    @Test
    void anotherTimeZoneIsRefused() throws IOException, InterruptedException {
        final String run = this.folder.resolve("run").toString();
        final TimeZone before = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
        try {
            assertEquals(SolveCommand.RED, this.run("sums", run));
        } finally {
            TimeZone.setDefault(before);
        }
        assertTrue(Files.readString(this.folder.resolve("run/faults.txt")).contains("-Duser.timezone=UTC"));
    }

    @Test
    void anUnknownOptionIsRed() throws InterruptedException {
        final String run = this.folder.resolve("run").toString();
        assertEquals(SolveCommand.RED, this.run("check", "1.0", "client", run, "--heep", "12g"));
    }

    @Test
    void comparingFindsADifferentGraph() throws IOException, InterruptedException {
        final Path one = this.graph("one", "a");
        final Path same = this.graph("same", "a");
        final Path other = this.graph("other", "b");
        assertEquals(SolveCommand.GOOD, this.run("compare", one.toString(), same.toString()));
        assertEquals(SolveCommand.RED, this.run("compare", one.toString(), other.toString()));
        assertTrue(this.said().contains("different files 7.txt"));
    }

    /** Everybody can read the console: it says each kind of row with its count and sum, and the digest, but no row. */
    @Test
    void theKindsAndTheDigestAreAllTheConsoleSaysAboutTheFlows() throws IOException, InterruptedException {
        final Path run = this.folder.resolve("run");
        SmallSolve.write(Files.createDirectories(run.resolve("raw2")), SmallSolve.whole(SmallSolve.rows()));
        assertEquals(SolveCommand.GOOD, this.run("digest", run.toString()));
        final List<String> made = Files.readAllLines(run.resolve("digest.txt"));
        assertTrue(made.size() > 1);
        final List<String> wanted = new ArrayList<>();
        made.subList(0, made.size() - 1).forEach(line -> wanted.add("public: digest of a kind: " + line));
        wanted.add("public: digest: " + made.getLast().substring("DIGEST ".length()));
        wanted.add("public: digest: GREEN");
        assertEquals(wanted, this.said().lines().toList());
    }

    @Test
    void aFaultInTheFlowsEndsRed() throws IOException, InterruptedException {
        final Path run = this.folder.resolve("run");
        final List<String> rows = new ArrayList<>(SmallSolve.rows());
        assertTrue(rows.remove("flow HUB_RELAY - PARAMETER_PASSING x:0 v:2:0:0 -"));
        SmallSolve.write(Files.createDirectories(run.resolve("raw2")), SmallSolve.whole(rows));
        assertEquals(SolveCommand.RED, this.run("digest", run.toString()));
        assertTrue(Files.readString(run.resolve("faults.txt")).contains("a target without its row"));
    }

    @Test
    void flowsThatCannotBeReadEndRed() throws IOException, InterruptedException {
        final Path run = this.folder.resolve("run");
        final List<String> written = SmallSolve.whole(SmallSolve.rows());
        SmallSolve.write(Files.createDirectories(run.resolve("raw2")), written.subList(0, written.size() - 1));
        assertEquals(SolveCommand.RED, this.run("digest", run.toString()));
        assertTrue(Files.readString(run.resolve("faults.txt")).contains("see digest.txt"));
    }

    private Path graph(final String name, final String content) throws IOException {
        final Path graph = Files.createDirectories(this.folder.resolve(name).resolve("graph"));
        for (final String file : List.of("names", "contexts", "passages")) {
            Files.writeString(graph.resolve(file + ".txt"), file);
        }
        for (int digit = 0; digit < 16; digit++) {
            Files.writeString(graph.resolve(Integer.toHexString(digit) + ".txt"), digit == 7 ? content : "");
        }
        return this.folder.resolve(name);
    }
}
