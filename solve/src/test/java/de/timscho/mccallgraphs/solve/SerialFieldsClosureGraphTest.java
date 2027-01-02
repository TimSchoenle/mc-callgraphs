package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;

/**
 * Option {@code serial-fields-closure} ({@link CallGraphRun#SERIAL_FIELDS_CLOSURE_OPTION}): the serialization field
 * reflector model reads a class's {@code serialPersistentFields} also when the static initialiser runs code before the
 * store, as long as that code's call closure ({@link InitialiserClosure}) cannot look the class's descriptor up. Tai-e
 * with the module's own plugin list on a serialization round trip through the JDK, without and with the option; each
 * class below has an empty {@code serialPersistentFields} and one non-transient field, whose object's
 * {@code writeExternal} a library passage reaches exactly when the reflector reads the field (as in
 * {@link SerialFieldGraphTest}).
 */
@SlowTest
class SerialFieldsClosureGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.io.ByteArrayOutputStream;
            import java.io.Externalizable;
            import java.io.ObjectInput;
            import java.io.ObjectOutput;
            import java.io.ObjectOutputStream;
            import java.io.ObjectStreamClass;
            import java.io.ObjectStreamField;
            import java.io.Serializable;

            abstract class Ext implements Externalizable {
                public void readExternal(ObjectInput in) { }
            }

            final class Calm extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Peeked extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Triggered extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Probed extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Foreign extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Registered extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Lambdaed extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Bitsy extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Hashed extends Ext { public void writeExternal(ObjectOutput out) { } }

            final class Arith {
                static int compute(int x) { return x * 31 + 7; }
            }

            final class Quiet implements Serializable {
                static final int N = Arith.compute(3);
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable calm;
            }

            final class Peek {
                static Object peek(Class<?> type) { return ObjectStreamClass.lookup(type); }
            }

            final class Looker implements Serializable {
                static final Object D = Peek.peek(Looker.class);
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable peeked;
            }

            final class Trigger {
                static final Object VALUE = ObjectStreamClass.lookup(Indirect.class);
            }

            final class Indirect implements Serializable {
                static final Object D = Trigger.VALUE;
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable triggered;
            }

            interface Probe { Object probe(); }

            final class Looking implements Probe {
                public Object probe() { return ObjectStreamClass.lookup(Virtual.class); }
            }

            final class Virtual implements Serializable {
                static final Object D = make().probe();
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable probed;
                static Probe make() { return new Looking(); }
            }

            final class Native implements Serializable {
                static { other(); }
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable foreign;
                private static native void other();
            }

            final class Natives implements Serializable {
                static { registerNatives(); }
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable registered;
                private static native void registerNatives();
            }

            final class Lambda implements Serializable {
                static final Runnable R = () -> { };
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable lambdaed;
            }

            final class Raw implements Serializable {
                static final long BITS = Double.doubleToRawLongBits(1.5);
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable bitsy;
            }

            final class Identity implements Serializable {
                static final int HASH = System.identityHashCode(Identity.class);
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable hashed;
            }

            public final class Driver {

                public static void main(String[] args) throws Exception {
                    ObjectOutputStream out = new ObjectOutputStream(new ByteArrayOutputStream());
                    Quiet quiet = new Quiet();
                    quiet.calm = new Calm();
                    out.writeObject(quiet);
                    Looker looker = new Looker();
                    looker.peeked = new Peeked();
                    out.writeObject(looker);
                    Indirect indirect = new Indirect();
                    indirect.triggered = new Triggered();
                    out.writeObject(indirect);
                    Virtual virtual = new Virtual();
                    virtual.probed = new Probed();
                    out.writeObject(virtual);
                    Native nat = new Native();
                    nat.foreign = new Foreign();
                    out.writeObject(nat);
                    Natives natives = new Natives();
                    natives.registered = new Registered();
                    out.writeObject(natives);
                    Lambda lambda = new Lambda();
                    lambda.lambdaed = new Lambdaed();
                    out.writeObject(lambda);
                    Raw raw = new Raw();
                    raw.bitsy = new Bitsy();
                    out.writeObject(raw);
                    Identity identity = new Identity();
                    identity.hashed = new Hashed();
                    out.writeObject(identity);
                    out.close();
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;";

    private static final String WRITE_EXTERNAL = "#writeExternal(Ljava/io/ObjectOutput;)V";

    private static final String SERIAL_PERSISTENT_FIELDS = "serialPersistentFields";

    /**
     * The JDK classes declaring a {@code serialPersistentFields} whose static initialiser runs code before the store
     * (a linear bytecode scan of the analysed JDK 25.0.5), reported with the closure's verdict.
     */
    private static final List<String> JDK_LATE_STORES = List.of(
            "java.lang.Class",
            "java.lang.invoke.MethodType",
            "java.math.BigInteger",
            "java.net.Inet6Address",
            "java.net.InetAddress",
            "java.net.URL",
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.Locale",
            "java.util.Random",
            "java.awt.Container",
            "java.util.logging.LogRecord");

    @TempDir
    static Path root;

    private static Set<String> writtenOff = Set.of();
    private static Set<String> writtenOn = Set.of();
    private static Map<String, List<String>> told = Map.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        writtenOff = written(run(jar, "off", ""));
        writtenOn = written(run(jar, "on", "serial-fields-closure:true;"));
        told = PremiseRowsTest.told("serial-fields-closure");
    }

    @Test
    void theInitialiserThatWasReadTellsTheFieldsItLeavesOut() {
        assertThat(told)
                .containsEntry(
                        "<fixture.Quiet: void <clinit>()>", List.of("<fixture.Quiet: java.io.Externalizable calm>"))
                .containsEntry(
                        "<fixture.Natives: void <clinit>()>",
                        List.of("<fixture.Natives: java.io.Externalizable registered>"))
                .doesNotContainKeys("<fixture.Looker: void <clinit>()>", "<fixture.Identity: void <clinit>()>");
    }

    private static Path run(final Path jar, final String name, final String rules) throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve("work-" + name),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS + rules + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        return out;
    }

    /** Without the option any code of another class before the store keeps every field (the narrow rule). */
    @Test
    void withoutTheOptionEveryLateStoreKeepsEveryField() {
        assertThat(writtenOff)
                .containsExactlyInAnyOrder(
                        "fixture/Calm",
                        "fixture/Peeked",
                        "fixture/Triggered",
                        "fixture/Probed",
                        "fixture/Foreign",
                        "fixture/Registered",
                        "fixture/Lambdaed",
                        "fixture/Bitsy",
                        "fixture/Hashed");
    }

    /**
     * With the option, code whose closure cannot look the descriptor up (plain arithmetic of another class, a
     * {@code registerNatives}, a lambda) lets the empty value be read; a closure that reaches
     * {@code ObjectStreamClass#lookup} directly, through another class's initialiser or through an interface call,
     * and one that reaches another native method, still keep every field.
     */
    @Test
    void withTheOptionOnlyClosuresThatMayLookTheDescriptorUpKeepEveryField() {
        assertThat(writtenOn)
                .containsExactlyInAnyOrder(
                        "fixture/Peeked", "fixture/Triggered", "fixture/Probed", "fixture/Foreign", "fixture/Hashed");
    }

    /**
     * With the option {@code java.lang.Class} reads its {@code serialPersistentFields} (the empty array its
     * initialiser stores after {@code runtimeSetup}, which calls only the native {@code registerNatives}); without it
     * the value stays unread.
     */
    @Test
    void javaLangClassReadsItsEmptySerialPersistentFieldsOnlyWithTheOption() {
        final JField field = persistent("java.lang.Class");
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        assertThat(SerialPersistentFields.read(field, hierarchy, true)).isEqualTo(Optional.of(List.of()));
        assertThat(SerialPersistentFields.read(field, hierarchy, false)).isEmpty();
    }

    /**
     * The closure refuses at the descriptor lookup itself, before it scans the lookup's own code, and at a native
     * method other than {@code registerNatives}.
     */
    @Test
    void theRefusalNamesTheDescriptorLookupOrTheNative() {
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        assertThat(SerialPersistentFields.closureRefusal(persistent("fixture.Looker"), hierarchy))
                .isEqualTo("reaches <java.io.ObjectStreamClass: java.io.ObjectStreamClass lookup(java.lang.Class)>");
        assertThat(SerialPersistentFields.closureRefusal(persistent("fixture.Native"), hierarchy))
                .isEqualTo("native <fixture.Native: void other()>");
        assertThat(SerialPersistentFields.closureRefusal(persistent("fixture.Natives"), hierarchy))
                .isNull();
        // intrinsics-no-serial-lookup: a listed JDK intrinsic (Double#doubleToRawLongBits) is harmless, an unlisted one
        // is not.
        assertThat(SerialPersistentFields.closureRefusal(persistent("fixture.Raw"), hierarchy))
                .isNull();
        assertThat(SerialPersistentFields.closureRefusal(persistent("fixture.Identity"), hierarchy))
                .startsWith("native <java.lang.System: ");
    }

    /** Reports the closure's verdict on each JDK class with a late store. */
    @Test
    void reportsTheVerdictOnTheJdkClassesWithALateStore() {
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        for (final String name : JDK_LATE_STORES) {
            final JClass type = hierarchy.getClass(name);
            final JField field = type == null ? null : type.getDeclaredField(SERIAL_PERSISTENT_FIELDS);
            final String verdict = field == null
                    ? "not in the analysed class set"
                    : SerialPersistentFields.read(field, hierarchy, true)
                            .map(entries -> "reads " + entries.size() + " entries")
                            .orElse("unread: " + SerialPersistentFields.closureRefusal(field, hierarchy));
            System.out.println("verdict\t" + name + "\t" + verdict);
        }
        assertThat(JDK_LATE_STORES).isNotEmpty();
    }

    @Test
    void theOptionIsAnUnsafeRuleOption() {
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;serial-fields-closure:true"))
                .containsExactly(CallGraphRun.SERIAL_FIELDS_CLOSURE_OPTION);
        assertThat(CallGraphRun.taieOptions("cs:ci;serial-fields-closure:true")).isEqualTo("cs:ci");
    }

    private static JField persistent(final String name) {
        final JClass type = World.get().getClassHierarchy().getClass(name);
        assertThat(type).isNotNull();
        final JField field = type.getDeclaredField(SERIAL_PERSISTENT_FIELDS);
        assertThat(field).isNotNull();
        return field;
    }

    /** The fixture classes whose {@code writeExternal} a library passage of the run's graph reaches. */
    private static Set<String> written(final Path out) throws IOException {
        final GraphSites graph = GraphSites.read(out);
        final Set<String> classes = new HashSet<>();
        for (int shard = 0; shard < 16; shard++) {
            for (final String row : Files.readAllLines(out.resolve(Integer.toHexString(shard) + ".txt"))) {
                addWritten(row.split("\t", -1)[1], graph, classes);
            }
        }
        return classes;
    }

    /** Adds the fixture classes whose {@code writeExternal} the library passages of a row's site column reach. */
    private static void addWritten(final String sites, final GraphSites graph, final Set<String> classes) {
        for (final String site : sites.split(";", -1)) {
            final int passage = site.indexOf('~');
            if (passage < 0) {
                continue;
            }
            for (final String node : graph.passageNodes(site.substring(passage + 1))) {
                final String callee = graph.name(node);
                if (callee.startsWith("fixture/") && callee.endsWith(WRITE_EXTERNAL)) {
                    classes.add(callee.substring(0, callee.indexOf('#')));
                }
            }
        }
    }
}
