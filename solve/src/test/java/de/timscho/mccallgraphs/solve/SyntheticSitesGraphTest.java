package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.config.LoggerConfigs;
import pascal.taie.ir.exp.InvokeStatic;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;

/**
 * Calls the analysis adds to a client method beside its code, on a fixture compiled in the test with the module's own
 * plugin list: each is written at the instruction it stands for, and one that stands for none fails the run.
 */
@SlowTest
class SyntheticSitesGraphTest {

    private static final String FIXTURE = """
            package fixture;

            final class Held {
                @Override
                @SuppressWarnings("removal")
                protected void finalize() { }
            }

            final class Plain { }

            public final class Driver {
                public static void main(String[] args) {
                    Object held = new Held();
                    Object plain = new Plain();
                    Object again = new Held();
                    keep(args.length > 0 ? "n" + held + args.length : "c" + args.length);
                    keep("p" + plain);
                    keep(String.valueOf(again));
                    keep(either(args.length > 1, args[0]));
                    kind(args);
                    keep(library.Helper.name(plain));
                    keep(twice(args[0]));
                }

                static String either(boolean first, String name) {
                    return first ? "a" + name : "b" + name;
                }

                static String twice(String name) {
                    return name + "-" + name;
                }

                static int kind(Object value) {
                    return switch (value) {
                        case String text -> text.length();
                        case Integer number -> number;
                        default -> value.hashCode();
                    };
                }

                static void keep(String text) { }

                static void mark() { }

                static final class Server { }

                static Server server() { return null; }
            }
            """;

    /**
     * A library of the client: outside the client jar, though the analysis counts it as an application class. Its call
     * on a lambda object fails dispatch (the lambda model gives its edge), a site without a target and a concatenation.
     */
    private static final String LIBRARY = """
            package library;

            public final class Helper {
                public static String name(Object value) {
                    Object none = null;
                    if (value == null) {
                        none.hashCode();
                    }
                    Runnable task = () -> { };
                    task.run();
                    return "h" + value;
                }
            }
            """;

    private static final String MAIN = "fixture/Driver#main([Ljava/lang/String;)V";
    private static final String EITHER = "fixture/Driver#either(ZLjava/lang/String;)Ljava/lang/String;";
    private static final String KIND = "fixture/Driver#kind(Ljava/lang/Object;)I";
    private static final String NAME = "library/Helper#name(Ljava/lang/Object;)Ljava/lang/String;";
    private static final String REGISTER = "java/lang/ref/Finalizer#register(Ljava/lang/Object;)V";
    /** javac turns an object operand into a string before the concatenation, so the model appends strings only. */
    private static final String APPEND_STRING =
            "java/lang/StringBuilder#append(Ljava/lang/String;)Ljava/lang/StringBuilder;";

    private static final String TO_STRING = "java/lang/StringBuilder#toString()Ljava/lang/String;";
    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    static Path root;

    private static Path classes = Path.of("");
    private static Path jar = Path.of("");
    private static Path library = Path.of("");
    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static Map<Integer, Set<String>> main = Map.of();
    private static List<String> unresolved = List.of();

    @BeforeAll
    static void analyse() throws IOException {
        classes = root.resolve("classes");
        final Path libraryClasses = Files.createDirectories(root.resolve("library-classes"));
        final Path helper = Files.writeString(
                Files.createDirectories(root.resolve("src/library")).resolve("Helper.java"),
                LIBRARY,
                StandardCharsets.UTF_8);
        final Path sources = Files.createDirectories(root.resolve("src/fixture"));
        final Path driver = Files.writeString(sources.resolve("Driver.java"), FIXTURE, StandardCharsets.UTF_8);
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", libraryClasses.toString(), helper.toString()))
                .isZero();
        assertThat(compiler.run(
                        null,
                        null,
                        null,
                        "-g",
                        "-cp",
                        libraryClasses.toString(),
                        "-d",
                        classes.toString(),
                        driver.toString()))
                .isZero();
        jar = ObjectMethodsGraphTest.jar(classes, root.resolve("fixture.jar"));
        library = ObjectMethodsGraphTest.jar(libraryClasses, root.resolve("library.jar"));
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                jar,
                List.of(library),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                options(ObjectMethodsGraphTest.modulePlugins()),
                ObjectMethodsGraphTest.SERVER_GETTER,
                KEY);
        graph = ObjectMethodsGraphTest.sites(out);
        main = Objects.requireNonNull(graph.get(MAIN), "the main method's sites");
        unresolved = Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8);
    }

    @Test
    void theFinalizerRegistrationIsACallOfEachAllocationOfAClassWithAFinalizer() throws IOException {
        final List<Integer> held = allocations("fixture/Held");
        final List<Integer> plain = allocations("fixture/Plain");
        assertThat(held).hasSize(2);
        assertThat(plain).hasSize(1);
        for (final int bci : held) {
            assertThat(main.get(bci)).as("the new instruction at " + bci).containsExactly(REGISTER);
        }
        assertThat(main).as("the allocation of a class without a finalizer").doesNotContainKey(plain.get(0));
        assertThat(main.entrySet().stream().filter(site -> site.getValue().contains(REGISTER)))
                .as("no registration elsewhere")
                .hasSize(2);
    }

    @Test
    void theModelOfAStringConcatenationIsACallOfItsInvokedynamicInstruction() throws IOException {
        final List<Integer> concatenations = ObjectMethodsGraphTest.indyBcis(classes, "Driver", "main");
        assertThat(concatenations).hasSize(3);
        assertThat(main.get(concatenations.get(0)))
                .as("the first branch of a conditional, whose two concatenations share their result, of an object")
                .containsExactlyInAnyOrder(APPEND_STRING, TO_STRING);
        assertThat(main.get(concatenations.get(1)))
                .as("the second branch, of a number only, which the model does not append")
                .containsExactly(TO_STRING);
        assertThat(main.get(concatenations.get(2)))
                .as("the concatenation of an object into an argument")
                .containsExactlyInAnyOrder(APPEND_STRING, TO_STRING);
    }

    @Test
    void interchangeableConcatenationsAreBothPlaced() throws IOException {
        final List<Integer> concatenations = ObjectMethodsGraphTest.indyBcis(classes, "Driver", "either");
        assertThat(concatenations)
                .as("two concatenations of the same variable into the result of one conditional")
                .hasSize(2);
        final Map<Integer, Set<String>> either = Objects.requireNonNull(graph.get(EITHER), "the sites of either");
        assertThat(either).containsOnlyKeys(concatenations);
        for (final int bci : concatenations) {
            assertThat(either.get(bci))
                    .as("the instruction at " + bci)
                    .containsExactlyInAnyOrder(APPEND_STRING, TO_STRING);
        }
    }

    @Test
    void aConcatenationWhoseModelIsPlacedIsNotListedButAnUnmodelledSiteIs() throws IOException {
        assertThat(unresolved)
                .as("every concatenation of the main method has its model's calls at its instruction")
                .noneMatch(row -> row.contains("StringConcatFactory"));
        final List<Integer> patterns = ObjectMethodsGraphTest.indyBcis(classes, "Driver", "kind");
        assertThat(patterns).hasSize(1);
        assertThat(unresolved)
                .as("a pattern switch, which no plugin models")
                .contains(KIND + "\t" + patterns.get(0) + "\tindy\tjava/lang/runtime/SwitchBootstraps#typeSwitch");
    }

    @Test
    void onlyTheClassesOfTheClientJarAreWritten() {
        // The analysis runs only if the dump keeps no unresolved call of the library: every kept call must belong to a
        // reached client site, and the library's failed dispatch on its lambda object belongs to none.
        assertThat(main.values())
                .as("the client's call of the library is kept")
                .anySatisfy(callees -> assertThat(callees).contains(NAME));
        assertThat(graph.keySet())
                .as("the library's methods, which the analysis reached, are not callers of the client")
                .isNotEmpty()
                .noneMatch(caller -> caller.startsWith("library/"));
        assertThat(unresolved)
                .as("nor are the library's unresolved sites listed")
                .noneMatch(row -> row.startsWith("library/"));
    }

    @Test
    void aCallAddedForNoInstructionFailsTheRun() throws IOException {
        final String plugins = ObjectMethodsGraphTest.modulePlugins();
        final String withStray = plugins.substring(0, plugins.length() - 1) + "," + StrayCall.class.getName() + "]";

        assertThatThrownBy(() -> CallGraphRun.analyse(
                        root.resolve("stray"),
                        root.resolve("stray-work"),
                        jar,
                        List.of(library),
                        "fixture.Driver",
                        List.of(),
                        List.of(),
                        List.of(),
                        options(withStray),
                        ObjectMethodsGraphTest.SERVER_GETTER,
                        KEY))
                .hasStackTraceContaining("fixture/Driver#mark")
                .hasStackTraceContaining("stands for no instruction of the class file");
        // The failed analysis leaves its log file in the work directory open; reset its logging so the file closes.
        LoggerConfigs.reconfigure();
        assertThat(root.resolve("stray")).doesNotExist();
    }

    private static String options(final String plugins) {
        return "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;" + plugins;
    }

    /** The bytecode indexes of the main method's new instructions of a class. */
    private static List<Integer> allocations(final String type) throws IOException {
        final MethodModel code = ClassFile.of().parse(classes.resolve("fixture/Driver.class")).methods().stream()
                .filter(candidate -> candidate.methodName().equalsString("main"))
                .findFirst()
                .orElseThrow();
        final List<Integer> found = new ArrayList<>();
        int bci = 0;
        for (final CodeElement element : code.code().map(CodeModel::elementList).orElseThrow()) {
            if (element instanceof Instruction instruction) {
                if (instruction instanceof NewObjectInstruction allocation
                        && allocation.className().asInternalName().equals(type)) {
                    found.add(bci);
                }
                bci += instruction.sizeInBytes();
            }
        }
        return found;
    }

    /** A plugin that adds a call of {@code Driver#mark} to the main method, standing for no instruction. */
    public static final class StrayCall implements Plugin {

        /** Set by the analysis, which instantiates the plugin by name, before any other call. */
        private @Nullable Solver solver;

        @Override
        public void setSolver(final Solver solver) {
            this.solver = solver;
        }

        @Override
        public void onNewCSMethod(final CSMethod method) {
            final JMethod container = method.getMethod();
            if (container.getName().equals("main")
                    && container.getDeclaringClass().getName().equals("fixture.Driver")) {
                final JMethod mark =
                        Objects.requireNonNull(container.getDeclaringClass().getDeclaredMethod("mark"));
                CallGraphDump.require(this.solver)
                        .addStmts(method, List.of(new Invoke(container, new InvokeStatic(mark.getRef(), List.of()))));
            }
        }
    }
}
