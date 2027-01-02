package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The step that only begins ends the analysis once it works on the calls, and is red if it does not get there. */
class SolveProcessTest {

    private static final String WORKS = "PTA progress: elapsed_s=10 iterations=5 methods=7 cs_call_edges=9";

    @TempDir
    private Path root;

    private final ByteArrayOutputStream said = new ByteArrayOutputStream();

    /** Stands for the analysis: says a line, then goes on for an hour or ends with a code. */
    static final class Analysis {

        private Analysis() {}

        public static void main(final String[] words) throws InterruptedException {
            System.out.println(words[0]);
            if (words[1].equals("on")) {
                Thread.sleep(Duration.ofHours(1));
            }
            System.exit(Integer.parseInt(words[1]));
        }
    }

    private SolveProcess process(final String line, final String end) throws IOException {
        final RunFolder folder = new RunFolder(this.root);
        Files.createDirectories(folder.start());
        final String classes = System.getProperty("java.class.path").replace("\\", "\\\\");
        Table.write(
                folder.command(), List.of("-cp", '"' + classes + '"', Analysis.class.getName(), '"' + line + '"', end));
        return new SolveProcess(
                folder,
                Duration.ofMinutes(2),
                Optional.empty(),
                new PublicLog(new PrintStream(this.said, true, StandardCharsets.UTF_8)));
    }

    @Test
    void theAnalysisIsEndedOnceItWorksOnTheCalls() throws IOException {
        final SolveProcess process = this.process(WORKS, "on");

        assertDoesNotThrow(process::begin);

        assertTrue(this.said.toString(StandardCharsets.UTF_8).contains("has read everything it is told"));
    }

    @Test
    void anAnalysisThatEndsBeforeIsRed() throws IOException {
        final SolveProcess process = this.process("unknown directive", "1");

        final Fault fault =
                assertThrows(RefusedException.class, process::begin).faults().getFirst();

        assertEquals(Fault.Kind.ANALYSIS, fault.kind());
        assertEquals(
                "public: begin: the analysis ended with code 1, no exception in its log",
                this.said.toString(StandardCharsets.UTF_8).strip());
    }

    /** Also a good code is no proof that it read everything. */
    @Test
    void anAnalysisThatSaysNothingIsRed() throws IOException {
        final SolveProcess process = this.process("nothing to do", "0");

        assertThrows(RefusedException.class, process::begin);
    }
}
