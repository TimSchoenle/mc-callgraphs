package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunCommandTest {
    private static final String RUN = "ab".repeat(32);

    @TempDir
    private Path folder;

    private final List<String> words = new ArrayList<>(List.of(
            "-Xmx3g",
            "-Dmccallgraphs.jdkImage=run\\runtime",
            "-Dmccallgraphs.release=0.1",
            "-Dtai.run=" + RUN,
            "-cp",
            "one.jar" + File.pathSeparator + "two.jar",
            "de.timscho.mccallgraphs.solve.CallGraphRun",
            "run",
            "graph",
            "work",
            "client.jar",
            "solve.jar",
            "lib|a.b:c:1/c-1.jar|libs/c-1.jar",
            "taie|one.jar|one.jar"));

    private RunCommand read() throws IOException {
        return RunCommand.read(Files.write(
                this.folder.resolve("command.txt"),
                this.words.stream()
                        .map(word -> '"' + word.replace("\\", "\\\\") + '"')
                        .toList()));
    }

    @Test
    void tellsWhatTheRunWasStartedWith() throws IOException {
        assertThat(this.read())
                .isEqualTo(new RunCommand(
                        RUN,
                        "0.1",
                        Path.of("client.jar"),
                        Path.of("run\\runtime"),
                        List.of(new RunCommand.Library("a.b:c:1/c-1.jar", Path.of("libs/c-1.jar"))),
                        List.of(Path.of("one.jar"), Path.of("two.jar"))));
    }

    @Test
    void refusesACommandThatIsNotClear() {
        this.words.addFirst("-Dtai.run=" + "cd".repeat(32));
        assertThatThrownBy(this::read).isInstanceOf(IOException.class).hasMessageContaining("-Dtai.run= 2 times");
        this.words.removeFirst();
        this.words.set(2, "-Dmccallgraphs.release=../0.1");
        assertThatThrownBy(this::read).isInstanceOf(IOException.class).hasMessageContaining("another form");
        this.words.remove(6);
        assertThatThrownBy(this::read).isInstanceOf(IOException.class).hasMessageContaining("starts no analysis");
    }

    @Test
    void refusesARowWithoutQuotes() throws IOException {
        final Path file = Files.writeString(this.folder.resolve("command.txt"), "-Xmx3g\n");
        assertThatThrownBy(() -> RunCommand.read(file)).isInstanceOf(IOException.class);
    }
}
