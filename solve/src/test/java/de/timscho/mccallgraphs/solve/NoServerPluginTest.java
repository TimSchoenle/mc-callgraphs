package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tai-e with {@link NoServerPlugin} on fixtures that declare a server type and the getter that returns it: an object of
 * a server subclass allocated from main loses its override as a target, and a fixture that allocates no server object
 * has the same graph with the plugin as without it; with the entries plugin, a client class whose every constructor
 * needs the server receives no entry object ({@link ServerSideClasses}).
 */
class NoServerPluginTest {

    /** Main allocates the integrated server and ticks it; the override is reached only through that object. */
    private static final String SERVER_SOURCE = """
            package fixture;

            public final class Main {
                public static class Server { public void tick() { } }

                public static final class Integrated extends Server {
                    @Override public void tick() { integratedTick(); }
                }

                public static class Level { public Server getServer() { return null; } }

                static void integratedTick() { }

                public static void main(String[] args) {
                    Server server = new Integrated();
                    server.tick();
                    new Level().getServer();
                }
            }
            """;

    /** The same declarations, but main allocates no server object. */
    private static final String CLIENT_SOURCE = """
            package fixture;

            public final class Main {
                public static class Server { public void tick() { } }

                public static final class Integrated extends Server {
                    @Override public void tick() { integratedTick(); }
                }

                public static class Level { public Server getServer() { return null; } }

                static final class Screen { void render() { draw(); } }

                static void integratedTick() { }

                static void draw() { }

                public static void main(String[] args) {
                    new Screen().render();
                    Server server = new Level().getServer();
                    if (server != null) { server.tick(); }
                }
            }
            """;

    /**
     * A root of an abstract client class whose subclasses override its hook: the server-side player takes the server in
     * one constructor and delegates to it from the other, its subclass calls that one, and the remote player has a
     * constructor without the server beside one with it.
     */
    private static final String RECEIVER_SOURCE = """
            package fixture;

            public final class Main {
                public static class Server { }

                public static class Level { public Server getServer() { return null; } }

                public abstract static class Entity {
                    public void load() { readAdditional(); }

                    abstract void readAdditional();
                }

                public static class Player extends Entity {
                    @Override void readAdditional() { playerRead(); }
                }

                public static class ServerPlayer extends Player {
                    public ServerPlayer(Server server, Level level) { }

                    public ServerPlayer(Level level) { this(level.getServer(), level); }

                    @Override void readAdditional() { serverRead(); }
                }

                public static final class FakePlayer extends ServerPlayer {
                    public FakePlayer(Level level) { super(level); }

                    @Override void readAdditional() { fakeRead(); }
                }

                public static final class RemotePlayer extends Player {
                    public RemotePlayer(Server server) { }

                    public RemotePlayer() { }

                    @Override void readAdditional() { remoteRead(); }
                }

                static void playerRead() { }

                static void serverRead() { }

                static void fakeRead() { }

                static void remoteRead() { }

                public static void main(String[] args) {
                    new Level().getServer();
                }
            }
            """;

    private static final String LOAD = "fixture/Main$Entity#load()V";
    private static final String GETTER = "fixture/Main$Level#getServer()Lfixture/Main$Server;";
    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    private static final String INTEGRATED_TICK = "fixture/Main$Integrated#tick()V";
    private static final String BASE = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;";
    private static final String WITHOUT = BASE + "plugins:[" + CallGraphDump.class.getName() + "]";
    private static final String WITH =
            BASE + "plugins:[" + NoServerPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]";
    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    Path root;

    @Test
    @WindowsLibrary
    void dropsTheServerAllocationSoItsOverrideIsNoTargetAndListsTheSite() throws IOException {
        final Path jar = this.fixtureJar(SERVER_SOURCE, "server");

        final SolvedCalls without = SolvedCalls.read(this.analyse(jar, "without", WITHOUT), KEY);
        assertThat(without.callees(MAIN))
                .as("without the premise the integrated server's override is a target of main's tick site")
                .contains(INTEGRATED_TICK);

        final Path dropped = this.analyse(jar, "with", WITH);
        final SolvedCalls with = SolvedCalls.read(dropped, KEY);
        assertThat(SolvedCalls.read(dropped, KEY).reached())
                .as("with the premise no server object exists, so its override is reached by nothing")
                .doesNotContain(INTEGRATED_TICK);
        assertThat(with.callees(MAIN)).isNotEmpty();
        assertThat(Files.readAllLines(dropped.resolve(CallGraphWriter.NO_SERVER), StandardCharsets.UTF_8))
                .as("the dropped site: main's allocation of the server subclass, at its new instruction")
                .containsExactly(MAIN + "\t0\tfixture/Main$Integrated");
        assertThat(Files.readString(dropped.resolve(CallGraphWriter.SUMMARY), StandardCharsets.UTF_8))
                .endsWith("no-server-dropped 1\n");
    }

    @Test
    @WindowsLibrary
    void leavesAGraphWithoutServerObjectsAsItIs() throws IOException {
        final Path jar = this.fixtureJar(CLIENT_SOURCE, "client");

        final Path without = this.analyse(jar, "without", WITHOUT);
        final Path with = this.analyse(jar, "with", WITH);

        try (Stream<Path> files = Files.list(without)) {
            for (final Path file : (Iterable<Path>) files::iterator) {
                final String name = file.getFileName().toString();
                final String expected = Files.readString(file, StandardCharsets.UTF_8);
                assertThat(Files.readString(with.resolve(name), StandardCharsets.UTF_8))
                        .as(name)
                        .isEqualTo(
                                CallGraphWriter.SUMMARY.equals(name) ? expected + "no-server-dropped 0\n" : expected);
            }
        }
        assertThat(Files.readAllLines(with.resolve(CallGraphWriter.NO_SERVER), StandardCharsets.UTF_8))
                .isEmpty();
        assertThat(Files.exists(without.resolve(CallGraphWriter.NO_SERVER)))
                .as("without the plugin no list is written")
                .isFalse();
    }

    @Test
    @WindowsLibrary
    void aClassWhoseEveryConstructorNeedsTheServerReceivesNoEntryObjectUnderThePremise() throws IOException {
        final Path jar = this.fixtureJar(RECEIVER_SOURCE, "receiver");
        final String entries = "plugins:[" + CallGraphEntries.class.getName() + ",";

        final SolvedCalls without = SolvedCalls.read(
                this.analyse(jar, "receiver-without", BASE + entries + CallGraphDump.class.getName() + "]", LOAD), KEY);
        assertThat(without.callees(LOAD))
                .as("without the premise every concrete client subclass receives the root")
                .contains("fixture/Main$ServerPlayer#readAdditional()V", "fixture/Main$FakePlayer#readAdditional()V");

        final Path with = this.analyse(
                jar,
                "receiver-with",
                BASE + entries + NoServerPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]",
                LOAD);
        final SolvedCalls graph = SolvedCalls.read(with, KEY);
        assertThat(graph.callees(LOAD))
                .as("a class with a constructor without the server keeps its object")
                .contains("fixture/Main$Player#readAdditional()V", "fixture/Main$RemotePlayer#readAdditional()V");
        assertThat(SolvedCalls.read(with, KEY).reached())
                .as("the server player takes the server or delegates to that constructor, its subclass calls it")
                .doesNotContain(
                        "fixture/Main$ServerPlayer#readAdditional()V", "fixture/Main$FakePlayer#readAdditional()V");
    }

    @Test
    void refusesThePluginWithoutAServerGetter() throws IOException {
        final Path jar = this.fixtureJar(CLIENT_SOURCE, "refused");

        assertThatThrownBy(() -> CallGraphRun.analyse(
                        this.root.resolve("refused"),
                        this.root.resolve("refused-work"),
                        jar,
                        List.of(),
                        "fixture.Main",
                        List.of(),
                        List.of(),
                        List.of(),
                        WITH,
                        "",
                        KEY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names no server getter");
    }

    private Path analyse(final Path jar, final String name, final String options, final String... roots)
            throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(roots),
                List.of(),
                options,
                GETTER,
                KEY);
        return out;
    }

    private Path fixtureJar(final String source, final String name) throws IOException {
        final Path sources = this.root.resolve(name + "-src");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve("Main.java"), source, StandardCharsets.UTF_8);
        final Path classes = this.root.resolve(name + "-classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), main.toString()))
                .isZero();
        final Path jar = this.root.resolve(name + ".jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }
}
