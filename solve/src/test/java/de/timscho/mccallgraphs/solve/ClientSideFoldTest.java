package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import de.timscho.mccallgraphs.solve.testing.Zones;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tai-e on a fixture whose tick tests the level's client-side getter: with the premise that every level is
 * client-side ({@link ClientSideFold}) the server branches are reached by nothing, without it they are, and the call
 * outside any test is reached either way.
 */
class ClientSideFoldTest {

    private static final String SOURCE = """
            package fixture;

            public final class Main {
                public interface Reader { boolean isClientSide(); }

                public static class Level implements Reader {
                    private final boolean client;

                    public Level(boolean client) { this.client = client; }

                    @Override public boolean isClientSide() { return this.client; }
                }

                public static final class ClientLevel extends Level {
                    public ClientLevel() { super(true); }
                }

                public static final class Region implements Reader {
                    @Override public boolean isClientSide() { return false; }
                }

                public static final class Other {
                    public boolean isClientSide() { return false; }
                }

                public static class Base {
                    public boolean isClientSide() { return true; }
                }

                public static final class Overriding extends Base {
                    @Override public boolean isClientSide() { return false; }
                }

                public static final class Untested {
                    public boolean isClientSide() { return true; }
                }

                static void serverAi() { }

                static void serverElse() { }

                static void render() { }

                static void always() { }

                static void regionServer() { }

                static void clientLevelServer() { }

                static void otherServer() { }

                static void storedServer() { }

                static void tick(Level level, ClientLevel client, Reader reader, Other other) {
                    if (!level.isClientSide()) {
                        serverAi();
                    }
                    if (level.isClientSide()) {
                        render();
                    } else {
                        serverElse();
                    }
                    if (!client.isClientSide()) {
                        clientLevelServer();
                    }
                    if (!reader.isClientSide()) {
                        regionServer();
                    }
                    if (!other.isClientSide()) {
                        otherServer();
                    }
                    boolean stored = level.isClientSide();
                    if (!stored) {
                        storedServer();
                    }
                    always();
                }

                public static void main(String[] args) {
                    ClientLevel level = new ClientLevel();
                    tick(level, level, new Region(), new Other());
                    new Untested();
                    new Overriding().isClientSide();
                }
            }
            """;

    private static final String GETTER = "fixture/Main$Level#isClientSide()Z";
    private static final String SERVER_AI = "fixture/Main#serverAi()V";
    private static final String SERVER_ELSE = "fixture/Main#serverElse()V";
    private static final String RENDER = "fixture/Main#render()V";
    private static final String ALWAYS = "fixture/Main#always()V";
    private static final String REGION_SERVER = "fixture/Main#regionServer()V";
    private static final String CLIENT_LEVEL_SERVER = "fixture/Main#clientLevelServer()V";
    private static final String OTHER_SERVER = "fixture/Main#otherServer()V";
    private static final String STORED_SERVER = "fixture/Main#storedServer()V";
    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphDump.class.getName() + "]";
    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    static Path fixture;

    /** The compiled fixture; no test writes it. */
    private static Path jar = Path.of("");

    @TempDir
    Path root;

    @BeforeAll
    static void compileFixture() throws IOException {
        jar = fixtureJar();
    }

    @Test
    @WindowsLibrary
    void theServerBranchesAreReachedOnlyWithoutThePremise() throws IOException {
        assertThat(this.names("without", ""))
                .as("without the premise both arms of every test are reached")
                .contains(
                        SERVER_AI,
                        SERVER_ELSE,
                        CLIENT_LEVEL_SERVER,
                        RENDER,
                        ALWAYS,
                        REGION_SERVER,
                        OTHER_SERVER,
                        STORED_SERVER);
        assertThat(this.names("with", GETTER))
                .as("with the premise the server arms of the tests on the level and its subclass are dead; the"
                        + " untested call, the test through an interface, the test of a class outside the level's"
                        + " hierarchy and the test of a stored result stay")
                .contains(RENDER, ALWAYS, REGION_SERVER, OTHER_SERVER, STORED_SERVER)
                .doesNotContain(SERVER_AI, SERVER_ELSE, CLIENT_LEVEL_SERVER);
    }

    @Test
    void foldsOnlyTheTestsOfTheGettersHierarchy() throws IOException {
        assertThat(ClientSideFold.write(jar, this.root.resolve("folded.jar"), GETTER))
                .as("the two tests on the level and the one on its subclass; not the interface's, the other"
                        + " class's or the stored result's")
                .isEqualTo(3);
    }

    @Test
    void theFoldedCopyIsTheSameInEveryTimeZone() throws IOException {
        final Map<String, byte[]> copies = Zones.inEach(zone -> {
            final Path copy = this.root.resolve(zone).resolve("folded.jar");
            ClientSideFold.write(jar, copy, GETTER);
            return Files.readAllBytes(copy);
        });

        assertThat(copies.values())
                .hasSize(3)
                .allSatisfy(copy -> assertThat(copy).isEqualTo(copies.get("UTC")));
    }

    @Test
    void tellsWhatThePremiseTookOutByMethod() throws IOException {
        ClientSideFold.write(jar, this.root.resolve("told.jar"), GETTER);

        assertThat(ClientSideFold.lastLosses()).singleElement().satisfies(loss -> {
            assertThat(loss.rule()).isEqualTo("client-side-getter");
            assertThat(loss.method()).startsWith("fixture/Main#tick(");
            assertThat(loss.names())
                    .as("three answered calls of the getter and three calls behind them")
                    .hasSize(6)
                    .first()
                    .asString()
                    .matches("call clientLevelServer\\(\\)V at \\d+");
        });
    }

    @Test
    void refusesAnOverriddenGetterAndAGetterWithoutATest() throws IOException {
        final Path target = this.root.resolve("refused.jar");

        assertThatThrownBy(() -> ClientSideFold.write(jar, target, "fixture/Main$Base#isClientSide()Z"))
                .as("a subclass's override may answer otherwise")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("overrides");
        assertThatThrownBy(() -> ClientSideFold.write(jar, target, "fixture/Main$Untested#isClientSide()Z"))
                .as("a premise that folds nothing")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no test");
        assertThatThrownBy(() -> ClientSideFold.write(jar, target, "fixture/Main$Other#absent()Z"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("declares no client-side getter");
    }

    @Test
    void refusesAGetterThatIsNoBooleanMethodKeyOrNotDeclared() throws IOException {
        final Path target = this.root.resolve("refused.jar");

        assertThatThrownBy(() -> ClientSideFold.write(jar, target, "fixture/Main$Level#getServer()Ljava/lang/Object;"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ClientSideFold.write(jar, target, "fixture/Main$Level#isClientSide(I)Z"))
                .as("a parameter would stay on the stack beside the receiver")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ClientSideFold.write(jar, target, "fixture/Absent#isClientSide()Z"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("declares no class");
    }

    private List<String> names(final String name, final String getter) throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS,
                "",
                getter,
                KEY);
        return Files.readAllLines(out.resolve(CallGraphWriter.NAMES), StandardCharsets.UTF_8);
    }

    private static Path fixtureJar() throws IOException {
        final Path sources = fixture.resolve("src");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve("Main.java"), SOURCE, StandardCharsets.UTF_8);
        final Path classes = fixture.resolve("classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), main.toString()))
                .isZero();
        final Path packed = fixture.resolve("fixture.jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(packed);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return packed;
    }
}
