package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A line with the words of a sorted message counts as that message, whatever values stand between them. */
class MessagesTest {

    private static final String STOP = "stop\tA\tlog\t0\trule {} is off for {}\twhy";
    private static final String SUSPECT = "suspect\tA\tlog\t0\tno class %s in §\twhy";
    private static final String KNOWN = "known\tA\tlog\t0\tall is well\twhy";

    @TempDir
    private Path folder;

    private Messages.Found found(final String... log) throws IOException, RefusedException {
        final Messages messages =
                Messages.read(Files.write(this.folder.resolve("messages.tsv"), List.of(STOP, SUSPECT, KNOWN)));
        return messages.in(Files.write(this.folder.resolve("run.log"), List.of(log)));
    }

    @Test
    void sortedMessagesAreFoundWithAnyValue() throws IOException, RefusedException {
        final Messages.Found found = this.found("x rule 7 is off for a/B", "no class a/B in c.jar", "all is well");
        assertEquals(List.of("x rule 7 is off for a/B"), found.stops());
        assertEquals(List.of("no class a/B in c.jar"), found.doubts());
    }

    @Test
    void anUnsortedLineThatGivesUpStops() throws IOException, RefusedException {
        assertEquals(1, this.found("the new rule stands down: no note").stops().size());
    }

    @Test
    void aListWithoutAMessageThatMattersIsRefused() {
        assertThrows(
                RefusedException.class,
                () -> Messages.read(Files.write(this.folder.resolve("none.tsv"), List.of(KNOWN))));
    }
}
