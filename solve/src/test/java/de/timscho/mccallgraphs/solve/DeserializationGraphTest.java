package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.language.classes.JMethod;

/**
 * The objects {@link DeserializationPlugin} creates at Java deserialization's reflective instantiations: Tai-e with the
 * module's own plugin list, once with the plugin added and once without it, on a program that only reads an object
 * from a stream. With the plugin, the reader's hooks, the constructors the JDK runs and the methods reached through
 * the deserialized objects' fields and record components are reached; without it, none is.
 */
@SlowTest
class DeserializationGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.io.ByteArrayInputStream;
            import java.io.Externalizable;
            import java.io.ObjectInput;
            import java.io.ObjectInputStream;
            import java.io.ObjectOutput;
            import java.io.Serializable;

            interface Task { void run(); }

            final class Revived implements Task, Serializable { public void run() { } }

            class Holder implements Serializable { Task task; }

            final class Hooked implements Serializable {
                private void readObject(ObjectInputStream in) { }
            }

            final class Resolving implements Serializable {
                private Object readResolve() { return this; }
            }

            final class Ext implements Externalizable {
                public Ext() { }
                public void readExternal(ObjectInput in) { }
                public void writeExternal(ObjectOutput out) { }
            }

            final class Hidden implements Externalizable {
                Hidden() { }
                public void readExternal(ObjectInput in) { }
                public void writeExternal(ObjectOutput out) { }
            }

            class Base { Base() { } }

            final class Sub extends Base implements Serializable { }

            class Locked { private Locked() { } Locked(int value) { } }

            final class Refused extends Locked implements Serializable {
                Refused() { super(1); }
                private void readObject(ObjectInputStream in) { }
            }

            abstract class Abstract implements Serializable {
                private void readObject(ObjectInputStream in) { }
            }

            final class Plain {
                private void readObject(ObjectInputStream in) { }
                private void readObjectNoData() { }
            }

            final class NoData implements Serializable {
                private void readObjectNoData() { }
            }

            interface Shape { void draw(); }

            final class Circle implements Shape, Serializable { public void draw() { } }

            record Frame(Shape shape) implements Serializable {
                Frame { shape.draw(); }
            }

            final class Marker {
                static void initialized() { }
                static void lambda() { }
                static void replaced() { }
            }

            final class Initialized implements Serializable {
                static { Marker.initialized(); }
            }

            abstract class SlotParent implements Serializable {
                private void readObject(ObjectInputStream in) { }
            }

            final class SlotChild extends SlotParent { }

            final class Swapped implements Serializable {
                private Object readResolve() { return new Replacement(); }
            }

            final class Replacement implements Task { public void run() { Marker.replaced(); } }

            class Mid implements Serializable { Mid() { } }

            final class Leaf extends Mid { }

            public final class Driver {
                public static void main(String[] args) throws Exception {
                    ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(args[0].getBytes()));
                    Object read = in.readObject();
                    if (read instanceof Holder holder) {
                        holder.task.run();
                    }
                    if (read instanceof Runnable runnable) {
                        runnable.run();
                    }
                    if (read instanceof Replacement replacement) {
                        replacement.run();
                    }
                    server();
                }

                static Object[] known() {
                    return new Object[] {Hooked.class, Resolving.class, Ext.class, Hidden.class, Sub.class,
                        Refused.class, Abstract.class, Plain.class, Circle.class, Frame.class, Revived.class,
                        Initialized.class, SlotChild.class, Swapped.class, Leaf.class, NoData.class, serialLambda()};
                }

                static Runnable serialLambda() { return (Runnable & Serializable) () -> Marker.lambda(); }

                static Server server() { return null; }
                static final class Server { }
            }
            """;

    private static final String PLUGIN = DeserializationPlugin.class.getName();
    private static final String DUMP = CallGraphDump.class.getName();

    /** The methods the plugin's model reaches, each by its own path. */
    private static final List<String> MODELLED = List.of(
            "<fixture.Hooked: void readObject(java.io.ObjectInputStream)>",
            "<fixture.Resolving: java.lang.Object readResolve()>",
            "<fixture.Ext: void <init>()>",
            "<fixture.Ext: void readExternal(java.io.ObjectInput)>",
            "<fixture.Base: void <init>()>",
            "<fixture.Revived: void run()>",
            "<fixture.Frame: void <init>(fixture.Shape)>",
            "<fixture.Circle: void draw()>",
            "<fixture.Marker: void initialized()>",
            "<fixture.SlotParent: void readObject(java.io.ObjectInputStream)>",
            "<fixture.NoData: void readObjectNoData()>",
            "<fixture.Driver: java.lang.Object $deserializeLambda$(java.lang.invoke.SerializedLambda)>",
            "<fixture.Marker: void lambda()>",
            "<fixture.Marker: void replaced()>");

    /** The methods no deserialized object reaches: its class is refused, abstract or not serializable. */
    private static final List<String> REFUSED = List.of(
            "<fixture.Refused: void readObject(java.io.ObjectInputStream)>",
            "<fixture.Hidden: void readExternal(java.io.ObjectInput)>",
            "<fixture.Hidden: void <init>()>",
            "<fixture.Abstract: void readObject(java.io.ObjectInputStream)>",
            "<fixture.Plain: void readObject(java.io.ObjectInputStream)>",
            "<fixture.Plain: void readObjectNoData()>",
            "<fixture.Mid: void <init>()>");

    @TempDir
    static Path root;

    private static final Set<String> WITH_PLUGIN = new HashSet<>();
    private static final Set<String> WITHOUT_PLUGIN = new HashSet<>();

    @BeforeAll
    static void analyse() throws IOException {
        final String plugins = ObjectMethodsGraphTest.modulePlugins();
        assertThat(plugins).contains(DUMP).doesNotContain(PLUGIN);
        WITH_PLUGIN.addAll(reached("with", plugins.replace(DUMP, PLUGIN + "," + DUMP)));
        WITHOUT_PLUGIN.addAll(reached("without", plugins));
    }

    /** The signatures of the fixture's methods the analysis reaches with the plugin list. */
    private static Set<String> reached(final String run, final String plugins) throws IOException {
        final Path base = root.resolve(run);
        CallGraphRun.analyse(
                base.resolve("graph"),
                base.resolve("work"),
                VarHandleGraphTest.compile(base.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;" + plugins,
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final Set<String> signatures = new HashSet<>();
        result.getCallGraph()
                .reachableMethods()
                .map(JMethod::getSignature)
                .filter(signature -> signature.startsWith("<fixture."))
                .forEach(signatures::add);
        return signatures;
    }

    /** With the plugin, every hook, constructor and field or component path of a deserializable class is reached. */
    @Test
    void thePluginReachesTheDeserializationPaths() {
        assertThat(WITH_PLUGIN).containsAll(MODELLED);
    }

    /** A class the JDK cannot instantiate from a stream gets no object, so its hooks stay unreached. */
    @Test
    void thePluginCreatesNoObjectOfARefusedClass() {
        assertThat(WITH_PLUGIN).doesNotContainAnyElementsOf(REFUSED);
    }

    /** Without the plugin (the module's profile), deserialization yields no object, so no modelled path is reached. */
    @Test
    void withoutThePluginNoDeserializationPathIsReached() {
        assertThat(WITHOUT_PLUGIN).doesNotContainAnyElementsOf(MODELLED).doesNotContainAnyElementsOf(REFUSED);
    }
}
