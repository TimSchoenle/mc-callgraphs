package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.language.classes.JMethod;

/**
 * Option {@code serial-stores-deserializable} ({@link CallGraphRun#SERIAL_STORES_DESERIALIZABLE_OPTION}): the
 * serialization field reflector model stores into a field only what {@code ObjectInputStream#readObject0} can return
 * ({@link DeserializableValues}). Tai-e with the module's own plugin list and {@link DeserializationPlugin} (so a stream
 * yields objects) on one program, without and with the option. Each value reaches the serializable fields
 * {@code Holder.task} and {@code Holder.payload} only through the reflector, and {@code Driver} runs
 * {@code task.run()} on both holders and {@code run()} on the first element of a {@code Runnable[]} payload; each
 * value's {@code run} calls its own mark, so a mark is reached exactly when its value reached a field.
 *
 * <p>The injected values (the non-serializable ones and an array) reach the reflector through a reflective call of
 * {@code ObjectStreamClass#setObjFieldValues}, which the fixture analysis resolves (it has no encapsulation rules)
 * while the JVM refuses its {@code setAccessible}: {@code java.base} does not open {@code java.io}. {@code Revived} and
 * the {@code readResolve} result come from the stream. No injected object of a serializable class: the stream yields
 * an object of every serializable class (here a twin of any such injected object), so the option's keeping one is
 * not visible in the graph.
 */
@SlowTest
class SerialStoresDeserializableGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.io.ByteArrayInputStream;
            import java.io.ObjectInputStream;
            import java.io.ObjectStreamClass;
            import java.io.Serializable;
            import java.lang.reflect.Method;

            final class Marks {
                static void lambda() { }
                static void plain() { }
                static void revived() { }
                static void resolved() { }
                static void arrayed() { }
            }

            final class Holder implements Serializable {
                Runnable task;
                Object payload;
            }

            final class Plain implements Runnable {
                public void run() { Marks.plain(); }
            }

            final class Arrayed implements Runnable {
                public void run() { Marks.arrayed(); }
            }

            final class Revived implements Runnable, Serializable {
                public void run() { Marks.revived(); }
            }

            final class Swap implements Serializable {
                private Object readResolve() {
                    Runnable swapped = () -> Marks.resolved();
                    return swapped;
                }
            }

            public final class Driver {

                public static void main(String[] args) throws Exception {
                    Holder made = new Holder();
                    Runnable lambda = () -> Marks.lambda();
                    inject(made, lambda);
                    inject(made, new Plain());
                    inject(made, new Runnable[] { new Arrayed() });
                    made.task.run();
                    if (made.payload instanceof Runnable[] tasks) {
                        tasks[0].run();
                    }
                    ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(new byte[0]));
                    Holder read = (Holder) in.readObject();
                    read.task.run();
                    server();
                }

                static void inject(Holder holder, Object value) throws Exception {
                    ObjectStreamClass desc = ObjectStreamClass.lookup(Holder.class);
                    Method set = ObjectStreamClass.class.getDeclaredMethod(
                            "setObjFieldValues", Object.class, Object[].class);
                    set.setAccessible(true);
                    set.invoke(desc, holder, new Object[] { value });
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;";

    private static final String LAMBDA = "<fixture.Marks: void lambda()>";
    private static final String PLAIN = "<fixture.Marks: void plain()>";
    private static final String REVIVED = "<fixture.Marks: void revived()>";
    private static final String RESOLVED = "<fixture.Marks: void resolved()>";
    private static final String ARRAYED = "<fixture.Marks: void arrayed()>";

    @TempDir
    static Path root;

    private static Set<String> reachedOff = Set.of();
    private static Set<String> reachedOn = Set.of();

    @BeforeAll
    static void analyse() throws IOException {
        reachedOff = reached("off", "");
        reachedOn = reached("on", "serial-stores-deserializable:true;");
    }

    /** The marks the analysis reaches with the rule options. */
    private static Set<String> reached(final String name, final String rules) throws IOException {
        final Path base = root.resolve(name);
        final String plugins = ObjectMethodsGraphTest.modulePlugins()
                .replace(
                        CallGraphDump.class.getName(),
                        DeserializationPlugin.class.getName() + "," + CallGraphDump.class.getName());
        CallGraphRun.analyse(
                base.resolve("graph"),
                base.resolve("work"),
                VarHandleGraphTest.compile(base.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS + rules + plugins,
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        return result.getCallGraph()
                .reachableMethods()
                .map(JMethod::getSignature)
                .filter(signature -> signature.startsWith("<fixture.Marks: "))
                .collect(Collectors.toUnmodifiableSet());
    }

    /** Without the option the reflector stores every value it gets: the non-serializable values reach the fields. */
    @Test
    void withoutTheOptionNonSerializableValuesReachTheSerializableField() {
        assertThat(reachedOff).containsExactlyInAnyOrder(LAMBDA, PLAIN, ARRAYED, REVIVED, RESOLVED);
    }

    /**
     * With the option the non-serializable lambda and the object of a non-serializable class no longer reach the
     * field; an array (whatever its elements), the serializable object from the stream and the lambda a
     * {@code readResolve} returns still do.
     */
    @Test
    void withTheOptionOnlyWhatDeserializationCanReturnReachesTheField() {
        assertThat(reachedOn).containsExactlyInAnyOrder(ARRAYED, REVIVED, RESOLVED);
    }

    @Test
    void theOptionIsAnUnsafeRuleOption() {
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;serial-stores-deserializable:true"))
                .containsExactly(CallGraphRun.SERIAL_STORES_DESERIALIZABLE_OPTION);
        assertThat(CallGraphRun.taieOptions("cs:ci;serial-stores-deserializable:true"))
                .isEqualTo("cs:ci");
    }
}
