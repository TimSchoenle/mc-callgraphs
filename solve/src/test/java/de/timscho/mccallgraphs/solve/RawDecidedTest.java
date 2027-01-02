package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.Main;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.plugin.util.LeftOut;
import pascal.taie.ir.exp.ArrayAccess;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;

/** The rows {@code left-out} of {@code decided.txt.gz}: what a rule of the solver refused at a call or at a parameter. */
@SlowTest
class RawDecidedTest {

    private static final String SOURCE = """
            package fixture;

            import java.lang.reflect.Method;

            public class Main {
                public void none() { }

                public void one(Object first) { }

                public void two(Object first, Object second) { }

                public static void main(String[] args) throws Exception {
                    for (Method method : Main.class.getDeclaredMethods()) {
                        method.invoke(new Main(), new Object[] {args});
                    }
                }
            }
            """;

    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";

    @TempDir
    Path root;

    @Test
    void aCallTellsWhatARuleRefusedThere() throws IOException {
        final LeftOut leftOut = this.solve();
        final List<String> rows = new ArrayList<>();
        final Map<String, Integer> found = new TreeMap<>();

        RawDecided.leftOut(leftOut.rows(), List.of(), rows, found);

        assertThat(rows)
                .filteredOn(row -> row.startsWith("left-out\t" + MAIN + "["))
                .singleElement()
                .asString()
                .matches(
                        "left-out\t[^\t]*\\[\\d+@\\d+]\targument-count=2: "
                                + "<fixture\\.Main: void none\\(\\)> \\| <fixture\\.Main: void two\\(java\\.lang\\.Object,java\\.lang\\.Object\\)>");
        assertThat(found).containsExactly(Map.entry("left-out", rows.size()));
    }

    @Test
    void aParameterIsNamedByItsVariable() throws IOException {
        this.solve();
        final JMethod two = Objects.requireNonNull(World.get()
                .getClassHierarchy()
                .getMethod("<fixture.Main: void two(java.lang.Object,java.lang.Object)>"));
        final LeftOut leftOut = new LeftOut();
        List.of("d", "b", "a", "c").forEach(thing -> leftOut.add("some-option", two, 1, thing));
        final List<String> rows = new ArrayList<>();

        RawDecided.leftOut(leftOut.rows(), List.of(), rows, new TreeMap<>());

        assertThat(rows)
                .containsExactly("left-out\tfixture/Main#two(Ljava/lang/Object;Ljava/lang/Object;)V[v"
                        + two.getIR().getParam(1).getIndex() + "]\tsome-option=4: a | b | c | d");
    }

    @Test
    void aRowThatDoesNotNameAllSaysSo() throws IOException {
        this.solve();
        final JMethod main = Objects.requireNonNull(World.get().getMainMethod());
        final LeftOut leftOut = new LeftOut();
        for (int number = 1000; number < 3000; number++) {
            leftOut.add("some-option", main, 0, "x" + number);
        }
        final List<String> rows = new ArrayList<>();

        RawDecided.leftOut(leftOut.rows(), List.of(), rows, new TreeMap<>());

        assertThat(rows).singleElement().asString().endsWith("\tsome-option=2000 first 3: x1000 | x1001 | x1002");
    }

    @Test
    void aStatementAndAFoldedMethodAreNamed() throws IOException {
        this.solve();
        final JMethod main = Objects.requireNonNull(World.get().getMainMethod());
        final Stmt made = main.getIR().getStmts().stream()
                .filter(New.class::isInstance)
                .findFirst()
                .orElseThrow();
        final LeftOut leftOut = new LeftOut();
        leftOut.add("server-getter", main, made, "fixture.Main");
        final List<String> rows = new ArrayList<>();
        final Map<String, Integer> found = new TreeMap<>();

        RawDecided.leftOut(
                leftOut.rows(),
                List.of(new FoldLoss("client-side-getter", MAIN, List.of("call run()V at 7"))),
                rows,
                found);

        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst())
                .startsWith("left-out\t" + MAIN + "[" + made.getIndex() + "@")
                .endsWith("]\tserver-getter=1: fixture.Main");
        assertThat(rows.getLast()).isEqualTo("left-out\t" + MAIN + "\tclient-side-getter=1: call run()V at 7");
        assertThat(found).containsExactly(Map.entry("left-out", 2));
    }

    /** The ninth and the tenth variable of the run, told in the wrong order and with the same thing: each store keeps a row of its own. */
    @Test
    void twoStoresTheSolverAddedDoNotShareAPlace() throws IOException {
        this.solve();
        final JMethod main = Objects.requireNonNull(World.get().getMainMethod());
        final Type array = World.get().getTypeSystem().getType("java.lang.Object[]");
        final Var value = new Var(main, "%value", array, -1);
        final Stmt ninth = new StoreArray(new ArrayAccess(new Var(main, "%dest9", array, -1), value), value);
        final Stmt tenth = new StoreArray(new ArrayAccess(new Var(main, "%dest10", array, -1), value), value);
        tenth.setBytecodeIndex(4);
        final LeftOut leftOut = new LeftOut();
        leftOut.add("some-option", main, tenth, "a");
        leftOut.add("some-option", main, ninth, "a");
        leftOut.add("other-option", main, ninth, "b");
        final List<String> rows = new ArrayList<>();

        RawDecided.leftOut(leftOut.rows(), List.of(), rows, new TreeMap<>());

        assertThat(rows)
                .containsExactly(
                        "left-out\t" + MAIN + "[-1@4.2]\tsome-option=1: a",
                        "left-out\t" + MAIN + "[-1.1]\tsome-option=1: a",
                        "left-out\t" + MAIN + "[-1.1]\tother-option=1: b");
    }

    @Test
    void equalRowsAreAFaultOrCounted() {
        final List<String> faults = new ArrayList<>();

        assertThat(RawDecided.joined(
                        List.of("left-out\tp\ta=1: x", "left-out\tq\ta=1: x", "held-target\tp\tx", "held-target\tp\tx"),
                        faults))
                .containsExactly(Map.entry("held-target", 1));
        assertThat(faults).isEmpty();

        assertThat(RawDecided.joined(List.of("left-out\tp\ta=1: x", "left-out\tp\ta=1: x"), faults))
                .containsExactly(Map.entry("left-out", 1));
        assertThat(faults).containsExactly("two places of the rows left-out have one name: left-out\tp\ta=1: x");
    }

    @Test
    void nothingRefusedIsNotTheSameAsNoRecorder() {
        final List<String> rows = new ArrayList<>();
        final Map<String, Integer> found = new TreeMap<>();

        RawDecided.leftOut(List.of(), List.of(), rows, found);
        assertThat(rows).isEmpty();
        assertThat(found).containsExactly(Map.entry("left-out", 0));

        found.clear();
        RawDecided.leftOut(null, List.of(), rows, found);
        assertThat(rows).containsExactly("left-out\t-\toff");
        assertThat(found).isEmpty();
    }

    /** Solves the small program and gives what the solver's rules refused. */
    private LeftOut solve() throws IOException {
        final Path source = Files.writeString(this.root.resolve("Main.java"), SOURCE, StandardCharsets.UTF_8);
        final Path classes = Files.createDirectories(this.root.resolve("classes"));
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(null, null, null, "-g", "-d", classes.toString(), source.toString()))
                .isZero();
        Main.main(
                "-cp",
                classes.toString(),
                "-m",
                "fixture.Main",
                "--output-dir",
                this.root.resolve("out").toString(),
                "-a",
                PointerAnalysis.ID
                        + "=cs:ci;implicit-entries:false;only-app:true;reflection-inference:string-constant;reflection-members:true");
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        return result.getResult(LeftOut.KEY);
    }
}
