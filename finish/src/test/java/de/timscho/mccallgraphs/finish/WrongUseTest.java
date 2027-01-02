package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class WrongUseTest {
    private final ByteArrayOutputStream console = new ByteArrayOutputStream();

    private int run(final String... words) {
        return new FinishCommand(
                        Path.of("none"), Path.of("none"), new PrintStream(this.console, true, StandardCharsets.UTF_8))
                .run(List.of(words));
    }

    @Test
    void saysHowItIsUsed() {
        assertThat(this.run("pack")).isEqualTo(FinishCommand.WRONG_USE);
        assertThat(this.run("solve", "run")).isEqualTo(FinishCommand.WRONG_USE);
        assertThat(this.run("release", "run")).isEqualTo(FinishCommand.WRONG_USE);
        assertThat(this.console.toString(StandardCharsets.UTF_8)).startsWith("usage: pack <folder");
    }

    /** As with a letter outside English on a Linux without a language. No system has a name with this sign. */
    @Test
    void saysWhatToSetForAFolderThatTheSystemCannotName() {
        assertThat(this.run("pack", "run" + (char) 0)).isEqualTo(FinishCommand.WRONG_USE);
        assertThat(this.console.toString(StandardCharsets.UTF_8))
                .startsWith("public: pack: ")
                .contains("LC_ALL=C.UTF-8");
    }
}
