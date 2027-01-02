package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunKeyTest {
    @TempDir
    private Path folder;

    private String client = "";
    private String library = "";
    private RunCommand command = new RunCommand("", "", Path.of(""), Path.of(""), List.of(), List.of());

    @BeforeEach
    void write() throws IOException {
        final Path program = Files.writeString(this.folder.resolve("client.jar"), "client");
        final Path jar = Files.writeString(this.folder.resolve("c-1.jar"), "library");
        this.client = "client " + Sums.of(program);
        this.library = "lib a.b:c:1/c-1.jar " + Sums.of(jar);
        this.command = new RunCommand(
                "", "", program, this.folder, List.of(new RunCommand.Library("a.b:c:1/c-1.jar", jar)), List.of());
    }

    private void ask(final String... rows) throws IOException {
        RunKey.read(Files.write(this.folder.resolve("key"), List.of(rows))).requireOf(this.command);
    }

    @Test
    void takesTheKeyOfTheRun() {
        assertThatCode(() -> this.ask(this.client, this.library, "options only-app:false;analysed-libraries:[]"))
                .doesNotThrowAnyException();
    }

    @Test
    void refusesAnotherProgramOrLibrary() {
        assertThatThrownBy(() -> this.ask("client 00", this.library)).hasMessageContaining("another program");
        assertThatThrownBy(() -> this.ask(this.client)).hasMessageContaining("other libraries");
        assertThatThrownBy(() -> this.ask(this.client, this.library, this.library + "0"))
                .hasMessageContaining("other libraries");
    }

    @Test
    void refusesAGraphWithoutTheCodeOfLibraries() {
        for (final String options : List.of("only-app:true", "a:b;only-app:true;c:d", "a:b;analysed-libraries:[x]")) {
            assertThatThrownBy(() -> this.ask(this.client, this.library, "options " + options))
                    .as(options)
                    .hasMessageContaining("left the code of libraries out");
        }
    }
}
