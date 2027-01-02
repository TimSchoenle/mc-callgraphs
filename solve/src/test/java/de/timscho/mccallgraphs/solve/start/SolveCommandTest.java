package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
                "public: inputs: RED, 1 faults, see faults.txt in the run's folder",
                this.said().strip());
        assertFalse(this.said().contains("secret"));
        assertTrue(Files.readString(run.resolve("faults.txt")).contains("secret/Name"));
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
