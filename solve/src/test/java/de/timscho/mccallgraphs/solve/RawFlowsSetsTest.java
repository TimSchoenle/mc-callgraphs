package de.timscho.mccallgraphs.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A block no longer holds the text of a set whose row stands in the file already; its rows then name the set by its number. */
class RawFlowsSetsTest {

    @BeforeEach
    void nameTheRun() {
        System.setProperty(RawFacts2.RUN, "0".repeat(64));
    }

    @AfterEach
    void forgetTheRun() {
        System.clearProperty(RawFacts2.RUN);
    }

    @Test
    void aSetWithItsRowInTheFileIsNamedByItsNumberInALaterBlock(@TempDir final Path folder) throws IOException {
        final Path file = folder.resolve("flows");
        try (RawFlows.Rows rows = new RawFlows.Rows(file, 1)) {
            for (final String row : List.of("left one ", "left two ")) {
                final RawFlows.Block block = new RawFlows.Block(rows);
                block.open(row + block.mark("[1,2]"));
                rows.add(block);
            }
        }
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            final List<String> written = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList();
            assertEquals(
                    List.of("set 0 [1,2]", "left one 0", "left two 0"),
                    written.subList(written.size() - 3, written.size()));
        }
    }
}
