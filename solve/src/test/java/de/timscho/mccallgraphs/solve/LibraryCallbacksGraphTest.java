package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The option {@code context-library-callbacks} of {@code cs:1-scopeHybrid} ({@link LibraryCallbacks}): a library
 * method that calls back what its caller hands in (a JDK {@code Optional#ifPresent} on its consumer, a library method
 * on a runnable cast from its parameter, a library handler on its own receiver that the client subclasses) is analysed
 * once for every caller without the option, so each client site reaches the others' callbacks; with it, each call is
 * analysed under its call site and reaches only its own. A library helper that calls nothing back keeps the empty
 * context.
 */
@SlowTest
class LibraryCallbacksGraphTest {

    /** A handler the client subclasses, a method that runs a runnable it gets as an object, and a plain helper. */
    private static final String LIBRARY_SOURCE = """
            package lib;

            public abstract class Handler {
                public final void read(Object message) { this.read0(message); }

                protected abstract void read0(Object message);

                public static void run(Object task) { ((Runnable) task).run(); }

                public static Object identity(Object value) { return value; }
            }
            """;

    /**
     * Two client sites per library method. The handler of the right site (setLevel's only caller) is reachable only
     * through the consumer the right site passes in: the F1 shape, where the left site must not reach it.
     */
    private static final String APPLICATION_SOURCE = """
            package fixture;

            import java.util.Optional;
            import lib.Handler;

            public final class Main {
                interface Step { void step(); }

                static final class LeftStep implements Step { @Override public void step() { leftIdentity(); } }

                static final class RightStep implements Step { @Override public void step() { rightIdentity(); } }

                static final class LeftHandler extends Handler {
                    @Override protected void read0(Object message) { leftRead(); }
                }

                static final class RightHandler extends Handler {
                    @Override protected void read0(Object message) { rightRead(); }
                }

                static void leftConsumer() { }

                static void handleLogin() { setLevel(); }

                static void setLevel() { }

                static void leftRun() { }

                static void rightRun() { }

                static void leftRead() { }

                static void rightRead() { }

                static void leftIdentity() { }

                static void rightIdentity() { }

                public static void main(String[] args) {
                    left(args.length > 0 ? "a" : null);
                    right(args.length > 1 ? "b" : null);
                }

                static void left(String value) {
                    Optional.ofNullable(value).ifPresent(present -> leftConsumer());
                    Handler.run((Runnable) () -> leftRun());
                    new LeftHandler().read(value);
                    ((Step) Handler.identity(new LeftStep())).step();
                }

                static void right(String value) {
                    Optional.ofNullable(value).ifPresent(present -> handleLogin());
                    Handler.run((Runnable) () -> rightRun());
                    new RightHandler().read(value);
                    ((Step) Handler.identity(new RightStep())).step();
                }
            }
            """;

    private static final String FULL = "cs:1-scopeHybrid;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;plugins:[" + CallGraphEntries.class.getName() + ","
            + CallGraphDump.class.getName() + "]";
    /** A scope that matches a client class without a method body, so every client method is outside the scopes. */
    private static final List<String> SCOPES = List.of("fixture/Main$Step");

    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String LEFT = "fixture/Main#left(Ljava/lang/String;)V";
    private static final String RIGHT = "fixture/Main#right(Ljava/lang/String;)V";
    private static final String LEFT_CONSUMER = "fixture/Main#leftConsumer()V";
    private static final String HANDLE_LOGIN = "fixture/Main#handleLogin()V";
    private static final String SET_LEVEL = "fixture/Main#setLevel()V";
    private static final String LEFT_RUN = "fixture/Main#leftRun()V";
    private static final String RIGHT_RUN = "fixture/Main#rightRun()V";
    private static final String LEFT_READ = "fixture/Main#leftRead()V";
    private static final String RIGHT_READ = "fixture/Main#rightRead()V";
    private static final String LEFT_IDENTITY = "fixture/Main#leftIdentity()V";
    private static final String RIGHT_IDENTITY = "fixture/Main#rightIdentity()V";
    private static final String IF_PRESENT = "java/util/Optional#ifPresent(Ljava/util/function/Consumer;)V";
    private static final String NEST_LEFT = "fixture/Main#nestLeft()V";
    private static final String RELAY_LEFT = "fixture/Main#relayLeft()V";
    private static final String NEST_LEFT_RUN = "fixture/Main#nestLeftRun()V";
    private static final String NEST_RIGHT_RUN = "fixture/Main#nestRightRun()V";
    private static final String RELAY_LEFT_RUN = "fixture/Main#relayLeftRun()V";
    private static final String RELAY_RIGHT_RUN = "fixture/Main#relayRightRun()V";

    @TempDir
    Path root;

    @Test
    void analysesEachCallOfACallbackCallerUnderItsSiteSoASiteReachesOnlyItsOwnCallbacks() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Handler", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final SolvedCalls merged = SolvedCalls.read(this.analyse(application, library, "merged", FULL), KEY);
        assertThat(merged.reach(LEFT))
                .as("without the option every callback caller is analysed once for both sites")
                .contains(LEFT_CONSUMER, HANDLE_LOGIN, SET_LEVEL, LEFT_RUN, RIGHT_RUN, LEFT_READ, RIGHT_READ);

        final Path apartGraph = this.analyse(application, library, "apart", FULL + ";context-library-callbacks:true");
        final SolvedCalls apart = SolvedCalls.read(apartGraph, KEY);
        assertThat(apart.reach(LEFT))
                .as("with it the left site reaches its own consumer, runnable and handler only; the right site's"
                        + " handler and the level writer behind it stay out")
                .contains(LEFT_CONSUMER, LEFT_RUN, LEFT_READ)
                .doesNotContain(HANDLE_LOGIN, SET_LEVEL, RIGHT_RUN, RIGHT_READ);
        assertThat(apart.reach(RIGHT))
                .as("and the right site its own")
                .contains(HANDLE_LOGIN, SET_LEVEL, RIGHT_RUN, RIGHT_READ)
                .doesNotContain(LEFT_CONSUMER, LEFT_RUN, LEFT_READ);
        assertThat(apart.callees(LEFT))
                .as("the JDK's ifPresent is a target of the left site under its own context")
                .contains(IF_PRESENT);
        assertThat(SolvedCalls.read(apartGraph, KEY).contexts())
                .as("the callback callers are analysed under their callers' sites")
                .anyMatch(context -> context.startsWith("[site " + LEFT))
                .anyMatch(context -> context.startsWith("[site " + RIGHT));

        assertThat(apart.reach(LEFT))
                .as("a helper that calls nothing back keeps the empty context: both sites' steps stay merged")
                .contains(LEFT_IDENTITY, RIGHT_IDENTITY);
        assertThat(edges(apart))
                .as("contexts only split the callback callers' analysis: every edge with them is an edge without them")
                .isSubsetOf(edges(merged))
                .hasSizeLessThan(edges(merged).size());
    }

    /**
     * Named context classes and the callback callers together: each call of a callback caller is still analysed under
     * its site when the run also names context classes that do not cover it, so the two options add up.
     */
    @Test
    void keepsTheCallbackCallersApartWhenTheRunAlsoNamesContextClasses() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Handler", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final SolvedCalls both = SolvedCalls.read(
                this.analyse(
                        application,
                        library,
                        "both",
                        FULL + ";context-classes:[java/lang/invoke/];context-library-callbacks:true"),
                KEY);

        assertThat(both.reach(LEFT))
                .as("the left site reaches its own callbacks only, as with the callback option alone")
                .contains(LEFT_CONSUMER, LEFT_RUN, LEFT_READ)
                .doesNotContain(HANDLE_LOGIN, SET_LEVEL, RIGHT_RUN, RIGHT_READ);
        assertThat(both.reach(RIGHT))
                .as("and the right site its own")
                .contains(HANDLE_LOGIN, SET_LEVEL, RIGHT_RUN, RIGHT_READ)
                .doesNotContain(LEFT_CONSUMER, LEFT_RUN, LEFT_READ);
    }

    /**
     * The value {@code client-sites}: each client call of a callback caller is still analysed under its site, so the two
     * client sites stay apart as under {@code true}.
     */
    @Test
    void keepsTheClientSitesApartWhenOnlyClientSitesTakeContexts() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Handler", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final Path graph =
                this.analyse(application, library, "client", FULL + ";context-library-callbacks:client-sites");
        final SolvedCalls client = SolvedCalls.read(graph, KEY);

        assertThat(client.reach(LEFT))
                .as("the left site reaches its own consumer, runnable and handler only")
                .contains(LEFT_CONSUMER, LEFT_RUN, LEFT_READ)
                .doesNotContain(HANDLE_LOGIN, SET_LEVEL, RIGHT_RUN, RIGHT_READ);
        assertThat(client.reach(RIGHT))
                .as("and the right site its own")
                .contains(HANDLE_LOGIN, SET_LEVEL, RIGHT_RUN, RIGHT_READ)
                .doesNotContain(LEFT_CONSUMER, LEFT_RUN, LEFT_READ);
    }

    /**
     * A callback caller that library code calls. Nested under another callback caller ({@code Nest#outer} calls
     * {@code Nest#inner}), the inner one's context at limit one is the outer one's call site under {@code true}, which
     * merges every client site of the outer one: the client sites meet in it under both values. Called from two library
     * relays that are no callback callers ({@code Relay#left}, {@code Relay#right}), the inner one is analysed under each
     * relay's site under {@code true}, so each client site reaches its own runnable; under {@code client-sites} a call
     * from library code takes the empty context and both relays' runnables meet: the precision the cap gives up. A
     * callback caller that the run also names among its context classes keeps their contexts at every site.
     */
    @Test
    void aCallbackCallerCalledFromLibraryCodeTakesTheEmptyContextUnderClientSites() throws IOException {
        final Path library = this.fixtureJar("""
                package lib;

                public final class Nest {
                    public static void outer(Runnable task) { inner(task); task.run(); }

                    public static void inner(Runnable task) { task.run(); }

                    public static final class Relay {
                        public static void left(Object task) { inner((Runnable) task); }

                        public static void right(Object task) { inner((Runnable) task); }
                    }
                }
                """, "lib", "Nest", List.of());
        final Path application = this.fixtureJar("""
                package fixture;

                import lib.Nest;

                public final class Main {
                    interface Step { void step(); }

                    static void nestLeftRun() { }

                    static void nestRightRun() { }

                    static void relayLeftRun() { }

                    static void relayRightRun() { }

                    static void nestLeft() { Nest.outer(() -> nestLeftRun()); }

                    static void nestRight() { Nest.outer(() -> nestRightRun()); }

                    static void relayLeft() { Nest.Relay.left((Runnable) () -> relayLeftRun()); }

                    static void relayRight() { Nest.Relay.right((Runnable) () -> relayRightRun()); }

                    public static void main(String[] args) {
                        nestLeft();
                        nestRight();
                        relayLeft();
                        relayRight();
                    }
                }
                """, "app", "Main", List.of(library));

        final SolvedCalls every = SolvedCalls.read(
                this.analyse(application, library, "every", FULL + ";context-library-callbacks:true"), KEY);
        final SolvedCalls client = SolvedCalls.read(
                this.analyse(application, library, "client", FULL + ";context-library-callbacks:client-sites"), KEY);

        assertThat(every.reach(RELAY_LEFT))
                .as("under true the inner callback caller is analysed under each relay's site")
                .contains(RELAY_LEFT_RUN)
                .doesNotContain(RELAY_RIGHT_RUN);
        assertThat(client.reach(RELAY_LEFT))
                .as("under client-sites a relay's call takes the empty context, so both relays' runnables meet")
                .contains(RELAY_LEFT_RUN, RELAY_RIGHT_RUN);
        assertThat(client.reach(NEST_LEFT))
                .as("nested under the outer callback caller the client sites meet under client-sites")
                .contains(NEST_LEFT_RUN, NEST_RIGHT_RUN);
        assertThat(every.reach(NEST_LEFT))
                .as("and under true, whose context of the inner one is the outer one's site for every client site")
                .contains(NEST_LEFT_RUN, NEST_RIGHT_RUN);

        final SolvedCalls named = SolvedCalls.read(
                this.analyse(
                        application,
                        library,
                        "named",
                        FULL + ";context-classes:[lib/Nest];context-library-callbacks:client-sites"),
                KEY);
        assertThat(named.reach(RELAY_LEFT))
                .as("a callback caller of the named context classes keeps their contexts at every site under"
                        + " client-sites, so the relays' runnables stay apart")
                .contains(RELAY_LEFT_RUN)
                .doesNotContain(RELAY_RIGHT_RUN);
    }

    /**
     * A library method whose only call on its receiver is an {@code invokespecial} (a {@code super} call, a superclass
     * constructor) dispatches nothing the caller hands in: it keeps the empty context even when the called type is a
     * supertype of a client class. A dispatched call on a handed-in runnable in the same library class takes contexts.
     */
    @Test
    void aSuperCallOnTheReceiverMakesNoCallbackCaller() throws IOException {
        final Path library = this.fixtureJar("""
                package lib;

                class Base {
                    public void hook() { }
                }

                public abstract class Hooked extends Base {
                    @Override public void hook() { super.hook(); }

                    public void call(Runnable task) { task.run(); }
                }
                """, "lib", "Hooked", List.of());
        final Path application = this.fixtureJar("""
                package fixture;

                import lib.Hooked;

                public final class Main {
                    interface Step { void step(); }

                    static final class Mine extends Hooked { }

                    static void hooks(Hooked hooked) { hooked.hook(); }

                    static void runs(Hooked hooked) { hooked.call(() -> { }); }

                    public static void main(String[] args) {
                        hooks(new Mine());
                        runs(new Mine());
                    }
                }
                """, "app", "Main", List.of(library));

        final Path graph = this.analyse(application, library, "super", FULL + ";context-library-callbacks:true");
        final List<String> contexts = SolvedCalls.read(graph, KEY).contexts();

        assertThat(contexts)
                .as("the runnable caller is analysed under its client site")
                .anyMatch(context -> context.startsWith("[site fixture/Main#runs("));
        assertThat(contexts)
                .as("the super call of hook and the superclass constructor call of Hooked's constructor give no"
                        + " context to the sites that call them")
                .noneMatch(context -> context.startsWith("[site fixture/Main#hooks("))
                .noneMatch(context -> context.startsWith("[site fixture/Main$Mine#<init>("));
    }

    /**
     * The calls {@link ObjectMethodsPlugin} generates for a record's {@code hashCode} have no statement index of their
     * own (Tai-e gives an added call the index -1). A record with two components whose {@code hashCode} is a library
     * callback caller ({@code Hooks#hashCode} calls {@code hook} on its receiver, a type the client subclasses) gives
     * that caller one context per generated call under {@code client-sites}: the export names each by the
     * invokedynamic site it stands for and its place among that site's generated calls, so the two contexts are
     * written apart, the same in every run, and each reaches only its own component's hook.
     */
    @Test
    void namesTheContextsOfTwoGeneratedRecordCallsApart() throws IOException {
        final Path library = this.fixtureJar("""
                package lib;

                public abstract class Hooks {
                    @Override public int hashCode() { this.hook(); return 1; }

                    protected abstract void hook();
                }
                """, "lib", "Hooks", List.of());
        final Path application = this.fixtureJar("""
                package fixture;

                import lib.Hooks;

                public final class Main {
                    interface Step { void step(); }

                    record Pair(Hooks left, Hooks right) { }

                    static final class LeftHooks extends Hooks { @Override protected void hook() { leftHook(); } }

                    static final class RightHooks extends Hooks { @Override protected void hook() { rightHook(); } }

                    static void leftHook() { }

                    static void rightHook() { }

                    public static void main(String[] args) {
                        System.exit(new Pair(new LeftHooks(), new RightHooks()).hashCode());
                    }
                }
                """, "app", "Main", List.of(library));
        final String options = FULL.replace(
                        CallGraphDump.class.getName(),
                        ObjectMethodsPlugin.class.getName() + "," + CallGraphDump.class.getName())
                + ";context-library-callbacks:client-sites";

        final Path first = this.analyse(application, library, "records", options);
        final Path second = this.analyse(application, library, "records-again", options);
        final SolvedGraph export = SolvedExports.assertAlike(first, second, KEY);

        final String hashCode = "lib/Hooks#hashCode()I";
        final List<String> hookContexts = new ArrayList<>();
        final Set<String> hooks = new HashSet<>();
        final SolvedGraph.Graph calls = export.graph();
        for (int node = 0; node < calls.nodeMethods().length; node++) {
            if (!export.program().methodKeys()[calls.nodeMethods()[node]].equals(hashCode)) {
                continue;
            }
            hookContexts.add(calls.contexts()[calls.nodeContexts()[node]]);
            final List<String> callees = new ArrayList<>();
            for (int site = calls.edges().sites().start(node);
                    site < calls.edges().sites().end(node);
                    site++) {
                for (int edge = calls.edges().callees().start(site);
                        edge < calls.edges().callees().end(site);
                        edge++) {
                    callees.add(export.program()
                            .methodKeys()[
                            calls.nodeMethods()[calls.edges().callees().value(edge)]]);
                }
            }
            assertThat(callees)
                    .as("each context of the callback caller dispatches to one component's hook")
                    .hasSize(1);
            hooks.addAll(callees);
        }
        assertThat(hookContexts)
                .as("one context per generated call, named by its invokedynamic site and its place there")
                .hasSize(2)
                .allMatch(context ->
                        context.matches("\\[site fixture/Main\\$Pair#hashCode\\(\\)I\\[objectmethods \\d+\\.\\d+]]"))
                .doesNotHaveDuplicates();
        assertThat(hooks)
                .containsExactlyInAnyOrder("fixture/Main$LeftHooks#hook()V", "fixture/Main$RightHooks#hook()V");
    }

    /** The calls of the client's methods, by the methods' keys, with every context projected away. */
    private static Set<String> edges(final SolvedCalls view) {
        final Set<String> edges = new HashSet<>();
        for (final String caller : view.reachedClient()) {
            view.callees(caller).forEach(callee -> edges.add(caller + " -> " + callee));
        }
        return edges;
    }

    private Path analyse(final Path jar, final Path library, final String name, final String options)
            throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(library),
                "fixture.Main",
                List.of(),
                List.of(),
                SCOPES,
                options,
                KEY);
        return out;
    }

    private Path fixtureJar(final String source, final String name, final String type, final List<Path> classPath)
            throws IOException {
        final Path sources = this.root.resolve(name + "-src");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve(type + ".java"), source, StandardCharsets.UTF_8);
        final Path classes = this.root.resolve(name + "-classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        final List<String> arguments = new ArrayList<>(List.of("-g", "-d", classes.toString()));
        if (!classPath.isEmpty()) {
            arguments.add("-cp");
            arguments.add(String.join(
                    File.pathSeparator, classPath.stream().map(Path::toString).toList()));
        }
        arguments.add(main.toString());
        assertThat(compiler.run(null, null, null, arguments.toArray(new String[0])))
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
