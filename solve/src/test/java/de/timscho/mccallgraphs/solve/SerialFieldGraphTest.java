package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.ir.stmt.Invoke;

/**
 * The {@code Unsafe} accesses of Java serialization's {@code ObjectStreamClass$FieldReflector}, which
 * {@link VarHandlePlugin} models as the serializable fields of each object only: Tai-e with the module's own plugin
 * list on a serialization round trip through the JDK. Each externalizable object is held by one field only, and the
 * writer hands every object its field reflector reads to {@code ObjectOutputStream#writeExternalData}, which calls its
 * {@code writeExternal}: that call has the object's class as a target exactly when the reflector reads the field.
 *
 * <p>The reader's side ({@code readTask}) is not asserted: the analysis creates no object at the reflective
 * instantiation of {@code ObjectStreamClass#newInstance}, so {@code readObject} returns no {@code Holder} under this
 * model; the coarse model reached one only through the objects its unbounded flows mixed into every field. The store
 * side ({@code setObjFieldValues}) is asserted only as a site of the model, as no fixture object reaches it.
 */
@SlowTest
class SerialFieldGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.io.ByteArrayInputStream;
            import java.io.ByteArrayOutputStream;
            import java.io.Externalizable;
            import java.io.ObjectInput;
            import java.io.ObjectInputStream;
            import java.io.ObjectOutput;
            import java.io.ObjectOutputStream;
            import java.io.ObjectStreamField;
            import java.io.Serializable;

            interface Task { void run(); }

            final class Revived implements Task, Serializable { public void run() { } }

            abstract class Ext implements Externalizable {
                public void readExternal(ObjectInput in) { }
            }

            final class Kept extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Hidden extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Plain extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Above extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Inherited extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Chosen extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Unlisted extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Muted extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Unshared extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Picked extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Skipped extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Typed extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Widened extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Recorded extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Delayed extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Ranked extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Unnamed extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Leaked extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Premature extends Ext { public void writeExternal(ObjectOutput out) { } }
            final class Clocked extends Ext { public void writeExternal(ObjectOutput out) { } }

            class Holder implements Serializable {
                Externalizable kept;
                transient Externalizable hidden;
                Task task;
            }

            final class Loose {
                Externalizable plain;
            }

            class Unserial {
                Externalizable above;
            }

            final class Mixed extends Unserial implements Serializable { }

            final class Derived extends Holder {
                Externalizable inherited;
            }

            final class Persistent implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = {
                    new ObjectStreamField("chosen", Externalizable.class)
                };
                transient Externalizable chosen;
            }

            final class Lister implements Serializable {
                static final ObjectStreamField[] serialPersistentFields = {
                    new ObjectStreamField("unlisted", Externalizable.class)
                };
                transient Externalizable unlisted;
            }

            final class Silent implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable muted;
            }

            final class Shared implements Serializable {
                static final ObjectStreamField[] NONE = new ObjectStreamField[0];
                private static final ObjectStreamField[] serialPersistentFields = NONE;
                Externalizable unshared;
            }

            final class Named implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = {
                    new ObjectStreamField("picked", Externalizable.class),
                    new ObjectStreamField("typed", String.class)
                };
                Externalizable picked;
                Externalizable skipped;
                Externalizable typed;
            }

            final class Computed implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = fields();
                transient Externalizable widened;
                private static ObjectStreamField[] fields() { return new ObjectStreamField[0]; }
            }

            record Rec(Externalizable recorded) implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = {};
            }

            class Base {
                static final String SEEN = String.valueOf(System.nanoTime());
            }

            final class Late extends Base implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable delayed;
            }

            class Rank implements Serializable {
                static int count;
                static final int SEEN = Lower.count;
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable ranked;
            }

            final class Lower extends Rank { }

            final class Variable implements Serializable {
                static String name = "other";
                private static final ObjectStreamField[] serialPersistentFields = {
                    new ObjectStreamField(name, Externalizable.class)
                };
                Externalizable unnamed;
            }

            final class Leaky implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = {
                    new ObjectStreamField("other", Externalizable.class)
                };
                Externalizable leaked;
                static ObjectStreamField[] fields() { return serialPersistentFields; }
            }

            final class Early implements Serializable {
                private static final ObjectStreamField[] serialPersistentFields = Early.NONE;
                static final ObjectStreamField[] NONE = new ObjectStreamField[0];
                Externalizable early;
            }

            final class Timer implements Serializable {
                static final long T = System.nanoTime();
                private static final ObjectStreamField[] serialPersistentFields = {};
                Externalizable clocked;
            }

            public final class Driver {

                public static void main(String[] args) throws Exception {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    ObjectOutputStream out = new ObjectOutputStream(bytes);
                    Holder holder = new Holder();
                    holder.kept = new Kept();
                    holder.hidden = new Hidden();
                    holder.task = new Revived();
                    out.writeObject(holder);
                    Loose loose = new Loose();
                    loose.plain = new Plain();
                    out.writeObject(loose);
                    Mixed mixed = new Mixed();
                    mixed.above = new Above();
                    out.writeObject(mixed);
                    Derived derived = new Derived();
                    derived.inherited = new Inherited();
                    out.writeObject(derived);
                    Persistent persistent = new Persistent();
                    persistent.chosen = new Chosen();
                    out.writeObject(persistent);
                    Lister lister = new Lister();
                    lister.unlisted = new Unlisted();
                    out.writeObject(lister);
                    Silent silent = new Silent();
                    silent.muted = new Muted();
                    out.writeObject(silent);
                    Shared shared = new Shared();
                    shared.unshared = new Unshared();
                    out.writeObject(shared);
                    Named named = new Named();
                    named.picked = new Picked();
                    named.skipped = new Skipped();
                    named.typed = new Typed();
                    out.writeObject(named);
                    Computed computed = new Computed();
                    computed.widened = new Widened();
                    out.writeObject(computed);
                    out.writeObject(new Rec(new Recorded()));
                    Late late = new Late();
                    late.delayed = new Delayed();
                    out.writeObject(late);
                    Rank rank = new Rank();
                    rank.ranked = new Ranked();
                    out.writeObject(rank);
                    Variable variable = new Variable();
                    variable.unnamed = new Unnamed();
                    out.writeObject(variable);
                    Leaky leaky = new Leaky();
                    leaky.leaked = new Leaked();
                    out.writeObject(leaky);
                    Early early = new Early();
                    early.early = new Premature();
                    out.writeObject(early);
                    Timer timer = new Timer();
                    timer.clocked = new Clocked();
                    out.writeObject(timer);
                    out.close();
                    ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()));
                    readTask((Holder) in.readObject());
                    server();
                }

                static void readTask(Holder holder) { holder.task.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String WRITE_EXTERNAL = "#writeExternal(Ljava/io/ObjectOutput;)V";

    @TempDir
    static Path root;

    /** The application methods a library passage of any analysed caller reaches. */
    private static final Set<String> PASSAGES = new HashSet<>();

    /** The methods holding the access sites the plugin modelled by serializable fields, one entry per site. */
    private static final List<String> SERIAL_SITES = new ArrayList<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final VarHandleSites sites = result.getResult(VarHandleSites.KEY, new VarHandleSites());
        for (final Invoke site : sites.serial()) {
            SERIAL_SITES.add(site.getContainer().getSignature());
        }
        final GraphSites graph = GraphSites.read(out);
        for (int shard = 0; shard < 16; shard++) {
            for (final String row : Files.readAllLines(out.resolve(Integer.toHexString(shard) + ".txt"))) {
                addPassages(row.split("\t", -1)[1], graph);
            }
        }
    }

    /** Adds the methods the library passages of a row's site column reach. */
    private static void addPassages(final String sites, final GraphSites graph) {
        for (final String site : sites.split(";", -1)) {
            final int passage = site.indexOf('~');
            if (passage < 0) {
                continue;
            }
            for (final String node : graph.passageNodes(site.substring(passage + 1))) {
                PASSAGES.add(graph.name(node));
            }
        }
    }

    /** Both {@code Unsafe} accesses of the field reflector, the read and the write, take the serializable model. */
    @Test
    void bothReflectorAccessesAreModelledBySerializableFields() {
        assertThat(SERIAL_SITES)
                .containsExactlyInAnyOrder(
                        "<java.io.ObjectStreamClass$FieldReflector: void getObjFieldValues(java.lang.Object,"
                                + "java.lang.Object[])>",
                        "<java.io.ObjectStreamClass$FieldReflector: void setObjFieldValues(java.lang.Object,"
                                + "java.lang.Object[],boolean)>");
    }

    /** The non-transient fields of a serializable class, its own and inherited ones, are read and written on. */
    @Test
    void theReflectorReadsTheSerializableFieldsOfASerializableClass() {
        assertThat(written()).contains("fixture/Kept", "fixture/Inherited");
    }

    /** A transient field is read when its class's {@code serialPersistentFields} names it. */
    @Test
    void aTransientFieldOfAClassWithSerialPersistentFieldsIsRead() {
        assertThat(written()).contains("fixture/Chosen");
    }

    /** A transient field is never read without {@code serialPersistentFields} of the JDK's modifiers. */
    @Test
    void aTransientFieldIsNotRead() {
        assertThat(written()).doesNotContain("fixture/Hidden", "fixture/Unlisted");
    }

    /** A field of a class that is not serializable is never read. */
    @Test
    void aFieldOfANonSerializableClassIsNotRead() {
        assertThat(written()).doesNotContain("fixture/Plain");
    }

    /** A field a serializable class inherits from one that is not is never read. */
    @Test
    void aFieldInheritedFromANonSerializableClassIsNotRead() {
        assertThat(written()).doesNotContain("fixture/Above");
    }

    /**
     * An empty {@code serialPersistentFields}, written in place or shared through another static final field of the
     * class (as {@code ObjectStreamClass} shares its {@code NO_FIELDS}), leaves the class no serial field.
     */
    @Test
    void anEmptySerialPersistentFieldsNamesNoField() {
        assertThat(written()).doesNotContain("fixture/Muted", "fixture/Unshared");
    }

    /**
     * A constant {@code serialPersistentFields} names only the fields whose name and type an entry matches: a field it
     * does not name is not read, nor one it names under another type.
     */
    @Test
    void aConstantSerialPersistentFieldsNamesOnlyItsFields() {
        assertThat(written()).contains("fixture/Picked").doesNotContain("fixture/Skipped", "fixture/Typed");
    }

    /** A {@code serialPersistentFields} whose value the analysis cannot read keeps every field, transient ones too. */
    @Test
    void anUnreadSerialPersistentFieldsKeepsEveryField() {
        assertThat(written()).contains("fixture/Widened");
    }

    /** A record keeps every field: the JDK ignores a record's {@code serialPersistentFields}, even an empty one. */
    @Test
    void aRecordIgnoresItsSerialPersistentFields() {
        assertThat(written()).contains("fixture/Recorded");
    }

    /**
     * A supertype's static initialiser that runs code of another class keeps every field: the JVM runs it after it
     * marks the class as being initialised, so that code may look the class's descriptor up while the field is null.
     */
    @Test
    void aSupertypeInitialiserRunningOtherCodeKeepsEveryField() {
        assertThat(written()).contains("fixture/Delayed");
    }

    /**
     * A static field read before the store, named through a subclass but declared by the class itself, initialises
     * only the class itself: the value is still read.
     */
    @Test
    void aStaticReadIsJudgedByTheClassDeclaringTheField() {
        assertThat(written()).doesNotContain("fixture/Ranked");
    }

    /** An entry whose name is not a string constant keeps every field. */
    @Test
    void aNonConstantEntryNameKeepsEveryField() {
        assertThat(written()).contains("fixture/Unnamed");
    }

    /** A {@code serialPersistentFields} a method of its nest loads, and so may change, keeps every field. */
    @Test
    void aSerialPersistentFieldsLoadedInItsNestKeepsEveryField() {
        assertThat(written()).contains("fixture/Leaked");
    }

    /**
     * A {@code serialPersistentFields} read from an empty static field before that field is stored is null when the
     * JDK reads it, so every field is kept.
     */
    @Test
    void anEmptyFieldLoadedBeforeItsStoreKeepsEveryField() {
        assertThat(written()).contains("fixture/Premature");
    }

    /** A call to another class in the class's own static initialiser before the store keeps every field. */
    @Test
    void anOwnInitialiserRunningOtherCodeBeforeTheStoreKeepsEveryField() {
        assertThat(written()).contains("fixture/Clocked");
    }

    /** The reflector reads exactly the fields the rules above keep, and no other fixture field. */
    @Test
    void theReflectorReadsExactlyTheKeptFields() {
        assertThat(written())
                .containsExactlyInAnyOrder(
                        "fixture/Kept",
                        "fixture/Inherited",
                        "fixture/Chosen",
                        "fixture/Picked",
                        "fixture/Widened",
                        "fixture/Recorded",
                        "fixture/Delayed",
                        "fixture/Unnamed",
                        "fixture/Leaked",
                        "fixture/Premature",
                        "fixture/Clocked");
    }

    /**
     * The fixture classes whose {@code writeExternal} a library passage reaches: only the writer's
     * {@code writeExternalData} calls it, on the objects handed to {@code writeObject} and those its field reflector
     * read.
     */
    private static Set<String> written() {
        final Set<String> classes = new HashSet<>();
        for (final String callee : PASSAGES) {
            if (callee.startsWith("fixture/") && callee.endsWith(WRITE_EXTERNAL)) {
                classes.add(callee.substring(0, callee.indexOf('#')));
            }
        }
        return classes;
    }
}
