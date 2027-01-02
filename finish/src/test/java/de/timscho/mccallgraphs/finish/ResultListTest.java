package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.packer.FileFact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResultListTest {
    private static final String RUN = "ab".repeat(32);

    @TempDir
    private Path folder;

    private Path raw = Path.of("");

    @BeforeEach
    void write() throws IOException {
        this.raw = Files.createDirectory(this.folder.resolve("raw2"));
        for (final String name : List.of("calls.bin.gz", "flows.txt.gz", "folded.txt.gz")) {
            Files.writeString(this.raw.resolve(name), name);
        }
        this.solverList(row(this.raw.resolve("calls.bin.gz")), "flows.txt.gz\tto come");
        this.list();
    }

    private static String row(final Path file) throws IOException {
        final FileFact fact = Sums.fact(file, String.valueOf(file.getFileName()));
        return fact.file() + "\t" + fact.bytes() + "\t" + fact.sha256();
    }

    private void solverList(final String... rows) throws IOException {
        final List<String> all = new ArrayList<>(List.of("# raw 3 facts " + RUN));
        all.addAll(List.of(rows));
        all.add("# end " + rows.length);
        Files.write(this.raw.resolve("facts.txt"), all);
    }

    /** The list of the whole result, made from what lies there now. */
    private void list() throws IOException {
        final List<String> rows = new ArrayList<>(List.of("# file\tbytes\tSHA-256"));
        try (Stream<Path> all = Files.list(this.raw)) {
            for (final Path file : all.sorted().toList()) {
                rows.add("raw2/" + row(file));
            }
        }
        Files.write(this.folder.resolve("result.tsv"), rows);
    }

    private List<String> facts() throws IOException {
        return ResultList.read(this.folder).facts("raw2", RUN);
    }

    @Test
    void namesTheFacts() throws IOException {
        assertThat(this.facts()).containsExactly("calls.bin.gz", "flows.txt.gz", "folded.txt.gz");
    }

    @Test
    void refusesAFileThatNoListNames() throws IOException {
        Files.writeString(this.raw.resolve("late.txt.gz"), "late");
        assertThatThrownBy(this::facts).isInstanceOf(IOException.class).hasMessageContaining("different files");
        this.list();
        assertThatThrownBy(this::facts).isInstanceOf(IOException.class).hasMessageContaining("different files");
    }

    @Test
    void refusesAMissingFile() throws IOException {
        Files.delete(this.raw.resolve("calls.bin.gz"));
        assertThatThrownBy(this::facts).isInstanceOf(IOException.class).hasMessageContaining("different files");
    }

    @Test
    void refusesListsThatDoNotAgree() throws IOException {
        this.solverList("calls.bin.gz\t12\t" + "0".repeat(64), "flows.txt.gz\tto come");
        this.list();
        assertThatThrownBy(this::facts).isInstanceOf(IOException.class).hasMessageContaining("calls.bin.gz is not");
    }

    @Test
    void refusesAFaultTheSolverNoted() throws IOException {
        this.solverList(
                "FAULT\ttwo objects of one text", row(this.raw.resolve("calls.bin.gz")), "flows.txt.gz\tto come");
        this.list();
        assertThatThrownBy(this::facts).isInstanceOf(IOException.class).hasMessageContaining("FAULT");
    }

    @Test
    void refusesFactsOfAnotherRun() {
        assertThatThrownBy(() -> ResultList.read(this.folder).facts("raw2", "cd".repeat(32)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("another run");
    }

    @Test
    void refusesAChangedFile() throws IOException {
        final ResultList list = ResultList.read(this.folder);
        Files.writeString(this.raw.resolve("calls.bin.gz"), "other");
        final FileFact changed = Sums.copy(this.raw.resolve("calls.bin.gz"), this.folder.resolve("copy"));
        assertThatThrownBy(() -> list.require("raw2", changed)).isInstanceOf(IOException.class);
    }
}
