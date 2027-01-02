package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The option {@code reflection-client-jars} says that Java itself makes no object of the game by reflection. That was
 * checked for single Java runtimes, so the option switches itself off on any other. This test solves one program on an
 * accepted Java and on one that is not: without the option, the log reader of Java could make the program's main class.
 */
@SlowTest
class ForeignJavaGraphTest {

    private static final String SOURCE = """
            package fixture;
            public class Driver {
                public static void main(String[] args) throws Exception {
                    System.setProperty("java.util.logging.config.class", "fixture.Driver");
                    java.util.logging.LogManager.getLogManager().readConfiguration();
                }
                static Server server() { return null; }
                static final class Server { }
            }
            """;

    private static final String MADE_BY_REFLECTION = "fixture/Driver#<init>()V";

    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    Path root;

    @Test
    void anotherJavaSwitchesTheOptionOffAndTheLogSaysWhy() throws IOException {
        final Path jar = VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", SOURCE);

        FinalProfile.analyse(
                this.root.resolve("accepted"),
                this.root.resolve("accepted-work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of("fixture/"),
                FinalProfile.options(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                KEY);
        // The notes of a real run accept the runtime of the game, never the Java of this test.
        FinalProfile.analyse(
                this.root.resolve("foreign"),
                this.root.resolve("foreign-work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of("fixture/"),
                FinalProfile.options(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                KEY,
                FinalProfile.LIBRARY_NOTES);

        assertThat(this.log("accepted-work"))
                .noneMatch(line -> line.startsWith("reflection-client-jars stands down"))
                .anyMatch(line -> line.startsWith("reflection-client-jars: "));
        assertThat(this.log("foreign-work"))
                .anyMatch(line -> line.startsWith("reflection-client-jars stands down"))
                .anyMatch(line -> line.startsWith("reflection-client-jars stand-down reason 1: ")
                        && line.contains("differs from its pin"));
        assertThat(SolvedCalls.read(this.root.resolve("accepted"), KEY).reached())
                .doesNotContain(MADE_BY_REFLECTION);
        assertThat(SolvedCalls.read(this.root.resolve("foreign"), KEY).reached())
                .contains(MADE_BY_REFLECTION);
    }

    @Test
    void aJavaThatWasNotCheckedIsRefused() throws IOException {
        final Path modules = Files.writeString(this.root.resolve("modules"), "another Java");
        assertThatThrownBy(() -> FinalProfile.requireTestJava(modules))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Temurin 25.0.5+8")
                .hasMessageContaining(modules.toString());
    }

    private List<String> log(final String work) throws IOException {
        try (Stream<Path> files = Files.walk(this.root.resolve(work))) {
            final Path log =
                    files.filter(file -> file.endsWith("tai-e.log")).findFirst().orElseThrow();
            return Files.readAllLines(log);
        }
    }
}
