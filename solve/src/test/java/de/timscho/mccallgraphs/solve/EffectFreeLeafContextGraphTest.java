package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.World;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Effect-free leaves under {@code cs:1-scopeHybrid} ({@link EffectFreeLeaves}): a getter of a primitive field called on
 * a receiver that holds several objects is analysed once under the empty context, so its call site has one
 * context-qualified edge per caller context instead of one per receiver object, and every answer read per method is
 * that of the graph without the rule. With the whole client in the scopes, {@code cs:1-clientHybrid} gives the scoped
 * methods the same contexts as {@code cs:1-scopeHybrid} without the rule, so its graph is the graph without it.
 */
@SlowTest
class EffectFreeLeafContextGraphTest {

    /**
     * Main calls the getter and one variant per disqualifying statement on a receiver that holds the three objects
     * {@code pick} allocates.
     */
    private static final String SOURCE = """
            package fixture;

            public final class Main {
                static final class Box {
                    static int count;
                    int value;
                    Object ref;
                    int[] values = new int[1];

                    Box(int value) { this.value = value; }

                    int value() { return value; }

                    int literal() { Object text = "x"; Object type = Box.class; return text == type ? 1 : 0; }

                    int fromStatic() { return Holder.VALUE; }

                    int element(Object[] given, int index) {
                        Object item = given[index];
                        return item instanceof Box ? ((Box) item).value : given.length;
                    }

                    int invokes() { return Math.abs(value); }

                    int allocates() { int[] fresh = new int[1]; return fresh.length; }

                    int storesField(int given) { this.value = given; return given; }

                    int storesArray(int given) { values[0] = given; return given; }

                    int storesStatic(int given) { count = given; return given; }

                    int throwsGiven(RuntimeException given) { throw given; }

                    Object reference() { return ref; }
                }

                static final class Holder {
                    static final int VALUE = Integer.parseInt("7");
                }

                static Box pick(int index) {
                    switch (index) {
                        case 0: return new Box(1);
                        case 1: return new Box(2);
                        default: return new Box(3);
                    }
                }

                public static void main(String[] args) {
                    Box box = pick(args.length);
                    int total = box.value();
                    total += box.literal();
                    total += box.fromStatic();
                    total += box.element(new Object[] {box}, 0);
                    total += box.invokes();
                    total += box.allocates();
                    total += box.storesField(total);
                    total += box.storesArray(total);
                    total += box.storesStatic(total);
                    try {
                        total += box.throwsGiven(new IllegalStateException());
                    } catch (RuntimeException caught) {
                        total++;
                    }
                    System.out.println(String.valueOf(box.reference()) + total);
                }
            }
            """;

    private static final String PLUGINS = ";implicit-entries:false;only-app:false;handle-invokedynamic:false;plugins:["
            + CallGraphEntries.class.getName() + "," + CallGraphDump.class.getName() + "]";
    private static final List<String> SCOPES = List.of("fixture/");
    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    private static final String BOX = "fixture/Main$Box#";
    private static final String GETTER = BOX + "value()I";
    private static final String BOX_CLASS = "fixture.Main$Box";

    /**
     * The leaves, by method name: the getter, reference literals, a static field whose class initializer only the leaf
     * triggers, an array element with an instanceof test, a cast and an array length.
     */
    private static final List<String> LEAVES = List.of("value", "literal", "fromStatic", "element");

    /** The variants, by method name, each with one statement (or return type) that makes it no leaf. */
    private static final List<String> VARIANTS =
            List.of("invokes", "allocates", "storesField", "storesArray", "storesStatic", "throwsGiven", "reference");

    @TempDir
    static Path root;

    private static Path without;
    private static Path with;
    private static JClass box;

    @BeforeAll
    static void analyseWithAndWithoutTheRule() throws IOException {
        final Path jar = fixtureJar();
        without = analyse(jar, "without", "cs:1-clientHybrid" + PLUGINS);
        with = analyse(jar, "with", "cs:1-scopeHybrid" + PLUGINS);
        box = Objects.requireNonNull(World.get().getClassHierarchy().getClass(BOX_CLASS), BOX_CLASS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"value", "literal", "fromStatic", "element"})
    void classifiesEachLeafOfOnlyLocalStatements(final String leaf) {
        assertThat(LEAVES).contains(leaf);
        assertThat(EffectFreeLeaves.isEffectFreeLeaf(method(leaf))).as(leaf).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"invokes", "allocates", "storesField", "storesArray", "storesStatic", "throwsGiven", "reference"
            })
    void classifiesNoVariantWithAnEscapingStatementOrAReferenceReturn(final String variant) {
        assertThat(VARIANTS).contains(variant);
        assertThat(EffectFreeLeaves.isEffectFreeLeaf(method(variant)))
                .as(variant + " has a pointer edge out of the method")
                .isFalse();
    }

    @Test
    void theGetterOnAMergedReceiverHasOneEdgePerCallerContextAndEachVariantOnePerReceiverObject() throws IOException {
        final SolvedCalls view = SolvedCalls.read(with, KEY);
        final SolvedCalls before = SolvedCalls.read(without, KEY);

        assertThat(before.contextEdges(MAIN, GETTER))
                .as("without the rule the getter has one edge per receiver object")
                .isEqualTo(3);
        assertThat(view.contextEdges(MAIN, GETTER))
                .as("main runs under its one entry context, so the getter's site has one edge")
                .isEqualTo(1);
        for (final String leaf : LEAVES) {
            final String callee = name(view, leaf);
            assertThat(before.contextEdges(MAIN, callee))
                    .as(leaf + " without the rule")
                    .isEqualTo(3);
            assertThat(view.contextEdges(MAIN, callee)).as(leaf).isEqualTo(1);
        }
        for (final String variant : VARIANTS) {
            final String callee = name(view, variant);
            assertThat(view.contextEdges(MAIN, callee))
                    .as(variant + " keeps its receiver contexts")
                    .isEqualTo(3);
        }
    }

    @Test
    void everyAnswerReadPerMethodIsTheAnswerWithoutTheRule() throws IOException {
        final SolvedCalls view = SolvedCalls.read(with, KEY);
        final SolvedCalls before = SolvedCalls.read(without, KEY);

        for (final String file : List.of("unresolved.txt", "false-instanceof.txt")) {
            assertThat(with.resolve(file)).as(file).hasSameTextualContentAs(without.resolve(file));
        }
        assertThat(view.reached()).as("the methods reached").isEqualTo(before.reached());
        assertThat(perMethod(view, view::calls))
                .as("each call's callees, those behind library code among them")
                .isEqualTo(perMethod(before, before::calls));
        assertThat(perMethod(view, view::reach)).as("each method's reach").isEqualTo(perMethod(before, before::reach));
        assertThat(view.nodeCount()).as("the getter's nodes merge").isLessThan(before.nodeCount());
    }

    private static JMethod method(final String name) {
        return Objects.requireNonNull(box.getDeclaredMethod(name), name);
    }

    /** The key of a variant, by the method name, from the graph's names. */
    private static String name(final SolvedCalls view, final String method) {
        for (final String name : view.reached()) {
            if (name.startsWith(BOX + method + "(")) {
                return name;
            }
        }
        throw new AssertionError("the graph names no " + method);
    }

    /** What a graph answers for each reached client method, by method key. */
    private static <T> Map<String, T> perMethod(final SolvedCalls view, final Function<String, T> answer) {
        final Map<String, T> answers = new TreeMap<>();
        view.reachedClient().forEach(method -> answers.put(method, answer.apply(method)));
        return answers;
    }

    private static Path analyse(final Path jar, final String name, final String options) throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                SCOPES,
                options,
                KEY);
        return out;
    }

    private static Path fixtureJar() throws IOException {
        final Path sources = root.resolve("src");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve("Main.java"), SOURCE, StandardCharsets.UTF_8);
        final Path classes = root.resolve("classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), main.toString()))
                .isZero();
        final Path jar = root.resolve("app.jar");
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
