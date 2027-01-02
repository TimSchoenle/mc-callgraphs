package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.context.TrieContext;
import pascal.taie.analysis.pta.core.cs.element.ArrayIndex;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.MapBasedCSManager;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.heap.AllocationSiteBasedModel;
import pascal.taie.analysis.pta.core.heap.HeapModel;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.analysis.pta.pts.PointsToSetFactory;
import pascal.taie.config.AnalysisOptions;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

/**
 * The serialization hooks {@code ObjectStreamClass} calls through a reflective {@code Method#invoke} on an object the
 * program writes ({@link SerializationHooksPlugin}): Tai-e with the module's own plugin list on a program that writes
 * the objects it allocates to an {@code ObjectOutputStream}. Each written object's private {@code writeObject} of every
 * serializable class of its chain is reached with the stream as its argument, and its {@code writeReplace} (declared
 * or inherited by the JDK's rules) is reached with its result written in its place; a serializable lambda's captured
 * values are written as the {@code SerializedLambda} that replaces it writes them. A hook the JDK does not call (wrong
 * signature, static, not private, private to a superclass, package-private in another package, refused for a
 * covariant return, a class that is not serializable) and the hooks of a class with no written object stay unreached.
 * A lambda object passes the casts to, and the stores into arrays of, the interfaces its {@code altMetafactory} flags
 * add and no other, also at a cast the analysis reaches before the method creating the lambda ({@code Lates}). In this
 * fixture the Tai-e fork's lambda classes do that; the fallback for the objects they do not type fully
 * ({@link LambdaInterfaceCasts}) is tested on objects built here and by {@link PhantomMarkerLambdaGraphTest}. A
 * parameter object of an entry, of a class that is not final, gets the hooks of its subclasses, an allocated one
 * does not ({@code Entries}). The fixture runs both context-insensitively and under the profile's context selector.
 */
@SlowTest
class SerializationHooksGraphTest {

    /** A superclass in another package, whose package-private {@code writeReplace} the JDK does not inherit. */
    private static final String OTHER = """
            package other;

            public class OtherBase implements java.io.Serializable {
                Object writeReplace() { return this; }
            }
            """;

    private static final String FIXTURE = """
            package fixture;

            import java.io.ByteArrayOutputStream;
            import java.io.Externalizable;
            import java.io.ObjectInput;
            import java.io.ObjectOutput;
            import java.io.ObjectOutputStream;
            import java.io.Serializable;

            final class Hooked implements Serializable {
                private void writeObject(ObjectOutputStream out) throws java.io.IOException {
                    out.writeObject(new Nested());
                }
            }

            final class Nested implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            abstract class SlotParent implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class SlotChild extends SlotParent {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class Replacing implements Serializable {
                private Object writeReplace() { return new Proxy(); }
            }

            final class Proxy implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            class InheritBase implements Serializable {
                protected Object writeReplace() { return this; }
            }

            final class InheritChild extends InheritBase { }

            class SamePackageBase implements Serializable {
                Object writeReplace() { return this; }
            }

            final class SamePackageChild extends SamePackageBase { }

            final class OtherChild extends other.OtherBase { }

            class CovariantBase implements Serializable {
                protected Object writeReplace() { return this; }
            }

            final class CovariantChild extends CovariantBase {
                @Override
                protected CovariantChild writeReplace() { return this; }
            }

            final class Ext implements Externalizable {
                public Ext() { }
                public void readExternal(ObjectInput in) { }
                public void writeExternal(ObjectOutput out) { }
            }

            final class Plain {
                private void writeObject(ObjectOutputStream out) { }
                private Object writeReplace() { return this; }
            }

            final class WrongParameter implements Serializable {
                private void writeObject(ObjectOutput out) { }
            }

            final class WrongReturn implements Serializable {
                private int writeObject(ObjectOutputStream out) { return 0; }
                private String writeReplace() { return ""; }
            }

            final class Static implements Serializable {
                private static void writeObject(ObjectOutputStream out) { }
                static Object writeReplace() { return null; }
            }

            final class Public implements Serializable {
                public void writeObject(ObjectOutputStream out) { }
            }

            class PrivateBase implements Serializable {
                private Object writeReplace() { return this; }
            }

            final class PrivateChild extends PrivateBase { }

            final class Unwritten implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
                private Object writeReplace() { return this; }
            }

            final class Captured implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            record Recorded(int value) implements Serializable {
                private Object writeReplace() { return this; }
            }

            class Unserializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class SerializableOnTop extends Unserializable implements Serializable { }

            interface Tagged { }

            final class Marks {
                static void tagged() { }
                static void untagged() { }
                static void serialUntagged() { }
                static void both() { }
                static void late() { }
            }

            interface Late { }

            final class Lates {
                static Object first() { return second(); }
                static Object second() { return third(); }
                static Object third() { return (Runnable & Late) () -> Marks.late(); }

                static void runLate(Object late) {
                    if (late instanceof Late cast) {
                        ((Runnable) cast).run();
                    }
                }
            }

            final class Stored implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class Stashed implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class Unstored {
                static void run() { }
            }

            interface Shape extends Serializable { }

            abstract class AbstractShape implements Shape {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class Square extends AbstractShape {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class Circle implements Shape {
                private void writeObject(ObjectOutputStream out) { }
            }

            class OpenBase implements Serializable { }

            final class OpenChild extends OpenBase {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class ClosedParameter implements Serializable {
                private void writeObject(ObjectOutputStream out) { }
            }

            class AllocatedBase implements Serializable { }

            final class AllocatedChild extends AllocatedBase {
                private void writeObject(ObjectOutputStream out) { }
            }

            final class Entries {
                static void written(OpenBase open, ClosedParameter closed) throws java.io.IOException {
                    ObjectOutputStream out = new ObjectOutputStream(new ByteArrayOutputStream());
                    out.writeObject(open);
                    out.writeObject(closed);
                    out.writeObject(new AllocatedBase());
                }
            }

            public final class Driver {
                public static void main(String[] args) throws Exception {
                    ObjectOutputStream out = new ObjectOutputStream(new ByteArrayOutputStream());
                    Captured captured = new Captured();
                    out.writeObject((Runnable & Serializable) () -> captured.hashCode());
                    Runnable tagged = (Runnable & Tagged) () -> Marks.tagged();
                    tagged.run();
                    Object untagged = (Runnable) () -> Marks.untagged();
                    if (untagged instanceof Tagged cast) {
                        ((Runnable) cast).run();
                    }
                    Object serial = (Runnable & Serializable) () -> Marks.serialUntagged();
                    if (serial instanceof Tagged serialCast) {
                        ((Runnable) serialCast).run();
                    }
                    Runnable both = (Runnable & Tagged & Serializable) () -> Marks.both();
                    if (both instanceof Tagged tag && tag instanceof Serializable) {
                        both.run();
                    }
                    Lates.runLate(Lates.first());
                    Stored stored = new Stored();
                    store(out, (Runnable & Serializable) () -> stored.hashCode());
                    Stashed stashed = new Stashed();
                    Serializable[] stash = new Serializable[1];
                    putFirst(stash, (Runnable & Serializable) () -> stashed.hashCode());
                    out.writeObject(stash[0]);
                    Tagged[] tags = new Tagged[1];
                    try {
                        putFirst(tags, (Runnable) () -> Unstored.run());
                        ((Runnable) tags[0]).run();
                    } catch (ArrayStoreException refused) {
                        refused.hashCode();
                    }
                    out.writeObject(new Recorded(1));
                    out.writeObject(new SerializableOnTop());
                    out.writeObject(new Hooked());
                    out.writeObject(new SlotChild());
                    out.writeObject(new Replacing());
                    out.writeObject(new InheritChild());
                    out.writeObject(new SamePackageChild());
                    out.writeObject(new OtherChild());
                    out.writeObject(new CovariantChild());
                    out.writeObject(new Ext());
                    out.writeObject(new Plain());
                    out.writeObject(new WrongParameter());
                    out.writeObject(new WrongReturn());
                    out.writeObject(new Static());
                    out.writeObject(new Public());
                    out.writeObject(new PrivateChild());
                    new Unwritten().hashCode();
                    server();
                }

                static void store(ObjectOutputStream out, Object lambda) throws java.io.IOException {
                    out.writeObject((Serializable) lambda);
                }

                static void putFirst(Object[] array, Object value) {
                    array[0] = value;
                }

                static Server server() { return null; }
                static final class Server { }
            }
            """;

    /** The hooks the JDK calls on the written objects, each by its own path, and the tagged lambda's body. */
    private static final List<String> CALLED = List.of(
            "<fixture.Hooked: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Nested: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.SlotParent: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.SlotChild: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Replacing: java.lang.Object writeReplace()>",
            "<fixture.Proxy: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.InheritBase: java.lang.Object writeReplace()>",
            "<fixture.SamePackageBase: java.lang.Object writeReplace()>",
            "<fixture.Ext: void writeExternal(java.io.ObjectOutput)>",
            "<fixture.Recorded: java.lang.Object writeReplace()>",
            "<fixture.Captured: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Marks: void tagged()>",
            "<fixture.Marks: void both()>",
            "<fixture.Marks: void late()>",
            "<fixture.Stored: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Stashed: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.OpenChild: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.ClosedParameter: void writeObject(java.io.ObjectOutputStream)>");

    /** The methods the JDK never calls as a hook on the written objects, or that belong to no written object. */
    private static final List<String> NOT_CALLED = List.of(
            "<fixture.Plain: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Plain: java.lang.Object writeReplace()>",
            "<fixture.WrongParameter: void writeObject(java.io.ObjectOutput)>",
            "<fixture.WrongReturn: int writeObject(java.io.ObjectOutputStream)>",
            "<fixture.WrongReturn: java.lang.String writeReplace()>",
            "<fixture.Static: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Static: java.lang.Object writeReplace()>",
            "<fixture.Public: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.PrivateBase: java.lang.Object writeReplace()>",
            "<other.OtherBase: java.lang.Object writeReplace()>",
            "<fixture.CovariantChild: fixture.CovariantChild writeReplace()>",
            "<fixture.CovariantChild: java.lang.Object writeReplace()>",
            "<fixture.CovariantBase: java.lang.Object writeReplace()>",
            "<fixture.Unwritten: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Unwritten: java.lang.Object writeReplace()>",
            "<fixture.Unserializable: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Marks: void untagged()>",
            "<fixture.Marks: void serialUntagged()>",
            "<fixture.Unstored: void run()>",
            "<fixture.Square: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.Circle: void writeObject(java.io.ObjectOutputStream)>",
            "<fixture.AllocatedChild: void writeObject(java.io.ObjectOutputStream)>");

    /**
     * The further entry, whose parameter objects (mock objects of the declared types) stand for objects of any subtype.
     */
    private static final String ENTRY = "fixture/Entries#written(Lfixture/OpenBase;Lfixture/ClosedParameter;)V";

    @TempDir
    static Path root;

    /** The fixture methods reached context-insensitively. */
    private static final Set<String> REACHED = new HashSet<>();

    /**
     * The fixture methods reached under the profile's context selector ({@code cs:1-scopeHybrid}, the fixture's
     * package its scope): the lambda objects and the hook receivers carry contexts there.
     */
    private static final Set<String> REACHED_HYBRID = new HashSet<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path fixture = root.resolve("fixture");
        final Path classes = compileOther(fixture);
        final Path jar = VarHandleGraphTest.compile(fixture, "fixture", FIXTURE, "-cp", classes.toString());
        analyseWith(jar, "graph", "work", List.of(), "cs:ci", REACHED);
        analyseWith(jar, "hybrid", "hybridWork", List.of("fixture/"), "cs:1-scopeHybrid", REACHED_HYBRID);
    }

    /** Analyses the fixture jar under the context selector and adds the fixture methods it reaches to the set. */
    private static void analyseWith(
            final Path jar,
            final String graph,
            final String work,
            final List<String> scopes,
            final String selector,
            final Set<String> reached)
            throws IOException {
        CallGraphRun.analyse(
                root.resolve(graph),
                root.resolve(work),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(ENTRY),
                List.of(),
                scopes,
                selector + ";implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        result.getCallGraph()
                .reachableMethods()
                .map(JMethod::getSignature)
                .filter(signature -> signature.startsWith("<fixture.") || signature.startsWith("<other."))
                .forEach(reached::add);
    }

    /**
     * Compiles the other package into the classes directory {@link VarHandleGraphTest#compile} jars, so the fixture
     * compiles against it and the jar holds both packages.
     */
    private static Path compileOther(final Path fixture) throws IOException {
        final Path sources = Files.createDirectories(fixture.resolve("src").resolve("other"));
        final Path file = Files.writeString(sources.resolve("OtherBase.java"), OTHER, StandardCharsets.UTF_8);
        final Path classes = Files.createDirectories(fixture.resolve("classes"));
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), file.toString()))
                .isZero();
        return classes;
    }

    /** Every hook the JDK calls on a written object is reached, with the stream and the replacement flowing. */
    @Test
    void theHooksOfTheWrittenObjectsAreReached() {
        assertThat(REACHED).containsAll(CALLED);
        assertThat(REACHED_HYBRID).as("under the profile's context selector").containsAll(CALLED);
    }

    /** A method the JDK does not call as a hook, or a hook of a class with no written object, stays unreached. */
    @Test
    void noOtherMethodIsReachedAsAHook() {
        assertThat(REACHED).doesNotContainAnyElementsOf(NOT_CALLED);
        assertThat(REACHED_HYBRID).as("under the profile's context selector").doesNotContainAnyElementsOf(NOT_CALLED);
    }

    /**
     * An object typed by an interface or an abstract class stands for each concrete subclass, so it gets the hooks of
     * each subclass's chain and of no class outside its subclasses.
     */
    @Test
    void anAbstractTypedObjectGetsTheHooksOfEachConcreteSubclass() {
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final JClass shape = Objects.requireNonNull(hierarchy.getClass("fixture.Shape"), "fixture.Shape");
        final JClass abstractShape =
                Objects.requireNonNull(hierarchy.getClass("fixture.AbstractShape"), "fixture.AbstractShape");

        assertThat(signatures(SerializationHooksPlugin.expandedTargets(
                        SerializationHooks.WRITE_OBJECT, shape, false, hierarchy)))
                .containsExactlyInAnyOrder(
                        "<fixture.AbstractShape: void writeObject(java.io.ObjectOutputStream)>",
                        "<fixture.Square: void writeObject(java.io.ObjectOutputStream)>",
                        "<fixture.Circle: void writeObject(java.io.ObjectOutputStream)>");
        assertThat(signatures(SerializationHooksPlugin.expandedTargets(
                        SerializationHooks.WRITE_OBJECT, abstractShape, false, hierarchy)))
                .containsExactlyInAnyOrder(
                        "<fixture.AbstractShape: void writeObject(java.io.ObjectOutputStream)>",
                        "<fixture.Square: void writeObject(java.io.ObjectOutputStream)>");
    }

    /**
     * An object that stands for any subtype of a class that is not final (the entry's parameter object of
     * {@code OpenBase}) gets the hooks of each concrete subclass; an object of exactly that class (the allocated
     * {@code AllocatedBase}) only those of its own chain, as does any object of a final class.
     */
    @Test
    void aStandInOfAClassThatIsNotFinalGetsTheHooksOfEachSubclass() {
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final JClass open = Objects.requireNonNull(hierarchy.getClass("fixture.OpenBase"), "fixture.OpenBase");
        final JClass closed =
                Objects.requireNonNull(hierarchy.getClass("fixture.ClosedParameter"), "fixture.ClosedParameter");

        assertThat(signatures(SerializationHooksPlugin.expandedTargets(
                        SerializationHooks.WRITE_OBJECT, open, true, hierarchy)))
                .containsExactly("<fixture.OpenChild: void writeObject(java.io.ObjectOutputStream)>");
        assertThat(SerializationHooksPlugin.expandedTargets(SerializationHooks.WRITE_OBJECT, open, false, hierarchy))
                .as("an object of exactly the class")
                .isEmpty();
        assertThat(signatures(SerializationHooksPlugin.expandedTargets(
                        SerializationHooks.WRITE_OBJECT, closed, true, hierarchy)))
                .as("a final class")
                .containsExactly("<fixture.ClosedParameter: void writeObject(java.io.ObjectOutputStream)>");
    }

    /**
     * Whether a lambda object may pass beyond its type is decided by its creation once per object (memo by the heap
     * model's dense object index), however often the store watches ask, with the same answers.
     */
    @Test
    void aLambdaObjectIsProbedByItsCreationOnceHoweverOftenItIsAsked() {
        final List<Obj> lambdas = lambdaObjects();
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(World.get().getTypeSystem());

        final List<Boolean> first =
                lambdas.stream().map(casts::mayPassBeyondType).toList();
        for (int round = 0; round < 3; round++) {
            assertThat(lambdas.stream().map(casts::mayPassBeyondType).toList()).isEqualTo(first);
        }

        assertThat(lambdas).as("indexed by the heap model").allMatch(lambda -> lambda.getIndex() >= 0);
        assertThat(casts.creationProbes()).as("one probe per object").isEqualTo(lambdas.size());
    }

    /** The memo keeps both answers: indexed objects of a heap model of this test, typed and untyped, asked again. */
    @Test
    void theMemoAnswersForAnIndexedObjectThatMayPassBeyondItsType() {
        final HeapModel heap = new AllocationSiteBasedModel(new AnalysisOptions(Map.of(
                "distinguish-string-constants", "all",
                "merge-string-objects", false,
                "merge-string-builders", false,
                "merge-exception-objects", false)));
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(World.get().getTypeSystem());
        final List<Obj> indexed = new ArrayList<>();
        final List<Boolean> expected = new ArrayList<>();
        for (final Obj lambda : addingLambdas()) {
            for (final boolean typed : List.of(true, false)) {
                final MockObj mock = (MockObj) (typed ? lambda : untyped(lambda));
                indexed.add(heap.getMockObj(mock.getDescriptor(), mock.getAllocation(), mock.getType(), null, true));
                expected.add(!typed);
            }
        }

        assertThat(indexed).isNotEmpty().allMatch(lambda -> lambda.getIndex() >= 0);
        for (int round = 0; round < 3; round++) {
            assertThat(indexed.stream().map(casts::mayPassBeyondType).toList()).isEqualTo(expected);
        }
        assertThat(casts.creationProbes()).as("one probe per object").isEqualTo(indexed.size());
    }

    /**
     * A store watch decides each element type once per lambda object ({@link LambdaInterfaceCasts#passesOf}), with
     * the decision of {@link LambdaInterfaceCasts#passes} for every type.
     */
    @Test
    void aStoreDecidesEachElementTypeOncePerLambdaObject() {
        final TypeSystem types = World.get().getTypeSystem();
        final List<Type> elementTypes = List.of(
                types.getClassType("java.io.Serializable"),
                types.getClassType("fixture.Tagged"),
                types.getClassType("java.lang.Object"));
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(types);
        final int adding = addingLambdas().size();
        for (final Obj lambda : lambdaObjects()) {
            final LambdaInterfaceCasts.Passes passes = casts.passesOf(lambda);
            for (int round = 0; round < 3; round++) {
                for (final Type elementType : elementTypes) {
                    assertThat(passes.test(elementType)).isEqualTo(casts.passes(lambda, elementType));
                }
            }
        }

        assertThat(adding).isPositive();
        assertThat(casts.passDecisions())
                .as("one decision per element type and lambda object that adds interfaces")
                .isEqualTo(adding * elementTypes.size());
    }

    /**
     * A lambda object that {@link LambdaInterfaceCasts#mayPassBeyondType} rules out passes no cast or store beyond its
     * type, checked against {@link LambdaInterfaceCasts#passes} for every class of the analysed program. The lambda
     * model types the fixture's lambda objects by their added interfaces, so all of them are ruled out; the same
     * creation typed by the functional interface alone is not.
     */
    @Test
    void aLambdaObjectRuledOutBeforeTheScansPassesNoTypeBeyondItsOwn() {
        final TypeSystem types = World.get().getTypeSystem();
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(types);
        final List<Obj> adding = addingLambdas();
        final List<Type> castTypes = World.get()
                .getClassHierarchy()
                .allClasses()
                .<Type>map(JClass::getType)
                .toList();

        assertThat(adding).isNotEmpty();
        for (final Obj lambda : adding) {
            assertThat(casts.mayPassBeyondType(lambda)).as("%s", lambda).isFalse();
            assertThat(castTypes).noneMatch(type -> casts.passes(lambda, type));

            final Obj untyped = untyped(lambda);
            assertThat(casts.mayPassBeyondType(untyped)).as("%s", untyped).isTrue();
        }
        assertThat(casts.passes(untyped(serializableLambda(casts)), types.getClassType("java.io.Serializable")))
                .as("an untyped lambda object passes beyond its type")
                .isTrue();
    }

    /**
     * Every added interface must be declared: the lambda object that adds {@code Tagged} and {@code Serializable},
     * typed by the lambda class of only one of them, stays a candidate and passes the other.
     */
    @Test
    void aLambdaObjectWhoseTypeDeclaresOneOfItsTwoAddedInterfacesStaysACandidate() {
        final TypeSystem types = World.get().getTypeSystem();
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(types);
        final ClassType runnable = types.getClassType("java.lang.Runnable");
        final ClassType serializable = types.getClassType("java.io.Serializable");
        final ClassType tagged = types.getClassType("fixture.Tagged");
        final MockObj both = (MockObj) lambdaOf(runnable, tagged, serializable);
        final Obj onlyTagged = withType(both, lambdaOf(runnable, tagged).getType());
        final Obj onlySerializable =
                withType(both, lambdaOf(runnable, serializable).getType());

        assertThat(casts.mayPassBeyondType(both)).isFalse();
        assertThat(casts.mayPassBeyondType(onlyTagged)).isTrue();
        assertThat(casts.passes(onlyTagged, serializable)).isTrue();
        assertThat(casts.passes(onlyTagged, tagged)).isFalse();
        assertThat(casts.mayPassBeyondType(onlySerializable)).isTrue();
        assertThat(casts.passes(onlySerializable, tagged)).isTrue();
        assertThat(casts.passes(onlySerializable, serializable)).isFalse();
    }

    /**
     * Only a class of the lambda model is ruled out by its declared superinterfaces: typed by an interface that
     * extends {@code Serializable}, the lambda object that adds {@code Serializable} stays a candidate.
     */
    @Test
    void aLambdaObjectTypedByAnInterfaceThatExtendsTheAddedOneStaysACandidate() {
        final TypeSystem types = World.get().getTypeSystem();
        final ClassType serializable = types.getClassType("java.io.Serializable");
        final ClassType shape = types.getClassType("fixture.Shape");
        final MockObj lambda = (MockObj) lambdaOf(types.getClassType("java.lang.Runnable"), serializable);

        assertThat(shape.getJClass().getInterfaces()).contains(serializable.getJClass());
        assertThat(new LambdaInterfaceCasts(types).mayPassBeyondType(withType(lambda, shape)))
                .isTrue();
    }

    /**
     * The registration of a store watch asks the solver for the value's set and then the array's, also when both are
     * empty: asking gives a variable its set, and the export tells an empty set from none.
     */
    @Test
    void theRegistrationOfAStoreWatchAsksForTheSetOfTheValueAndThenOfTheArray() {
        final List<Obj> candidates = candidateObjects();
        final StoreModel store = new StoreModel(0, candidates, false);
        final StoreModel oneVariable = new StoreModel(0, candidates, true);

        store.register();
        oneVariable.register();

        assertThat(store.asked).containsExactly(store.value, store.array);
        assertThat(oneVariable.asked.stream().distinct()).containsExactly(oneVariable.array);
    }

    /**
     * The store watches add the facts of a full scan at every event, in its order: random events of the array and the
     * value of {@code array[0] = value}, with lambda objects typed by their added interfaces, the same typed by the
     * functional interface alone and other objects, over sets that grow from the small to the large form. The model is
     * the loop over all objects of the unchanged side and the new objects of the changed one, deciding by
     * {@link LambdaInterfaceCasts#passes} alone.
     */
    @Test
    void theStoreWatchesAddWhatAFullScanAtEveryEventAdds() {
        final List<Obj> candidates = candidateObjects();
        int rescanned = 0;
        for (int seed = 0; seed < 200; seed++) {
            rescanned += new StoreModel(seed, candidates, false).run();
        }
        assertThat(rescanned)
                .as("array events that found an untyped lambda object already in the value")
                .isPositive();
    }

    /** The same for {@code a[i] = a}, where each event is one of both sides and takes all objects of both. */
    @Test
    void theStoreWatchOfOneVariableAddsWhatAFullScanAtEveryEventAdds() {
        final List<Obj> candidates = candidateObjects();
        int rescanned = 0;
        for (int seed = 0; seed < 200; seed++) {
            rescanned += new StoreModel(seed, candidates, true).run();
        }
        assertThat(rescanned).as("events that stored a lambda object").isPositive();
    }

    /**
     * A watched store in the plugin, driven by a solver of this test that holds the points-to sets and records the
     * facts, and the model of the plugin's facts. The store is that of {@code Driver.putFirst}, found by the plugin, or
     * for one variable a store of the array of {@code putFirst} into itself, handed to the plugin's watch step.
     */
    private static final class StoreModel {

        private final int seed;

        private final Random random;

        private final CSManager manager = new MapBasedCSManager();

        private final PointsToSetFactory sets = new PointsToSetFactory(this.manager.getObjectIndexer());

        private final TypeSystem types = World.get().getTypeSystem();

        private final LambdaInterfaceCasts reference = new LambdaInterfaceCasts(this.types);

        private final Map<Pointer, PointsToSet> pointsTo = new HashMap<>();

        /** The pointers the plugin asked the solver for the set of, in order. */
        private final List<Pointer> asked = new ArrayList<>();

        private final List<String> added = new ArrayList<>();

        private final List<String> expected = new ArrayList<>();

        private final Context context = new TrieContext.Factory<Object>().getEmptyContext();

        private final JMethod method = Objects.requireNonNull(World.get()
                .getClassHierarchy()
                .getMethod("<fixture.Driver: void putFirst(java.lang.Object[],java.lang.Object)>"));

        private final CSVar array;

        private final CSVar value;

        private final List<CSObj> objects;

        private StoreModel(final int seed, final List<Obj> candidates, final boolean oneVariable) {
            this.seed = seed;
            this.random = new Random(seed);
            final StoreArray store = this.method.getIR().getStmts().stream()
                    .filter(StoreArray.class::isInstance)
                    .map(StoreArray.class::cast)
                    .findFirst()
                    .orElseThrow();
            this.array =
                    this.manager.getCSVar(this.context, store.getArrayAccess().getBase());
            this.value = oneVariable ? this.array : this.manager.getCSVar(this.context, store.getRValue());
            // indexed in random order, so that the indexes are no order of arrival
            final List<Obj> drawn = new ArrayList<>(candidates);
            Collections.shuffle(drawn, this.random);
            this.objects = drawn.stream()
                    .map(object -> this.manager.getCSObj(this.context, object))
                    .collect(Collectors.toCollection(ArrayList::new));
        }

        /** Runs the events and compares the facts; the array events whose value held an untyped lambda object. */
        private int run() {
            Collections.shuffle(this.objects, this.random);
            // some runs start with objects there before the method is reached
            if (this.random.nextBoolean()) {
                this.grow(this.array);
                this.grow(this.value);
            }
            final SerializationHooksPlugin plugin = this.register();
            this.expect(this.pts(this.value), this.pts(this.array));
            assertThat(this.added).as("seed %d, registration", this.seed).isEqualTo(this.expected);
            int rescanned = 0;
            for (int event = 0; event < 24; event++) {
                final CSVar changed = this.random.nextBoolean() ? this.array : this.value;
                final PointsToSet diff = this.grow(changed);
                if (diff.isEmpty()) {
                    continue;
                }
                plugin.onNewPointsToSet(changed, diff);
                rescanned += this.expectEvent(changed, diff);
                assertThat(this.added).as("seed %d, event %d", this.seed, event).isEqualTo(this.expected);
                if (this.random.nextInt(4) == 0) {
                    // an equal set takes the place of the variable's set, as shared sets do
                    this.pointsTo.computeIfPresent(this.value, (pointer, set) -> set.copy());
                }
            }
            return rescanned;
        }

        /** A plugin that watches the store. */
        private SerializationHooksPlugin register() {
            final SerializationHooksPlugin plugin = new SerializationHooksPlugin();
            plugin.setSolver(this.solver());
            if (this.value.equals(this.array)) {
                plugin.watchStore(this.array, this.value);
            } else {
                plugin.onNewMethod(this.method);
                plugin.onNewCSMethod(this.manager.getCSMethod(this.context, this.method));
            }
            return plugin;
        }

        /** Expects the facts of one event; 1 if it added some and is no event of the value alone. */
        private int expectEvent(final CSVar changed, final PointsToSet diff) {
            final int before = this.expected.size();
            if (this.value.equals(this.array)) {
                this.expect(this.pts(this.value), this.pts(this.array));
            } else if (changed.equals(this.value)) {
                this.expect(diff, this.pts(this.array));
                return 0;
            } else {
                this.expect(this.pts(this.value), diff);
            }
            return this.expected.size() > before ? 1 : 0;
        }

        private void expect(final PointsToSet lambdas, final PointsToSet arrays) {
            for (final CSObj lambda : lambdas) {
                if (!LambdaAnalysis.isLambdaObj(lambda.getObject())) {
                    continue;
                }
                for (final CSObj element : arrays) {
                    if (element.getObject().getType() instanceof ArrayType arrayType
                            && this.reference.passes(lambda.getObject(), arrayType.elementType())) {
                        this.expected.add(fact(this.manager.getArrayIndex(element), lambda));
                    }
                }
            }
        }

        private PointsToSet grow(final CSVar variable) {
            final PointsToSet delta = this.sets.make();
            final int size = this.random.nextInt(1, this.random.nextBoolean() ? 4 : 14);
            for (int i = 0; i < size; i++) {
                delta.addObject(this.objects.get(this.random.nextInt(this.objects.size())));
            }
            return this.pts(variable).addAllDiff(delta);
        }

        private PointsToSet pts(final Pointer pointer) {
            return this.pointsTo.computeIfAbsent(pointer, key -> this.sets.make());
        }

        private static String fact(final Pointer pointer, final CSObj object) {
            return ((ArrayIndex) pointer).getArray().getIndex() + " <- " + object.getIndex();
        }

        private Solver solver() {
            return (Solver) Proxy.newProxyInstance(
                    Solver.class.getClassLoader(), new Class<?>[] {Solver.class}, (proxy, called, arguments) -> {
                        return switch (called.getName()) {
                            case "getOptions" -> new AnalysisOptions(Map.of());
                            case "getTypeSystem" -> this.types;
                            case "getCSManager" -> this.manager;
                            case "getPointsToSetOf" -> {
                                this.asked.add((Pointer) arguments[0]);
                                yield this.pts((Pointer) arguments[0]);
                            }
                            case "addPointsTo" -> {
                                this.added.add(fact((Pointer) arguments[0], (CSObj) arguments[1]));
                                yield null;
                            }
                            default -> throw new UnsupportedOperationException(called.toString());
                        };
                    });
        }
    }

    /** The objects the events draw from; limited in the order of a stable key, so each run draws the same ones. */
    private static List<Obj> candidateObjects() {
        final Comparator<Obj> stable = Comparator.comparing(object -> object.getType() + " " + object);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final List<Obj> adding = addingLambdas().stream().sorted(stable).toList();
        final List<Obj> candidates = new ArrayList<>(adding);
        lambdaObjects().stream()
                .filter(lambda -> !adding.contains(lambda))
                .sorted(stable)
                .limit(20)
                .forEach(candidates::add);
        adding.forEach(lambda -> candidates.add(untyped(lambda)));
        final Map<Type, Integer> arraysOfType = new HashMap<>();
        result.getObjects().stream()
                .filter(object -> object.getType() instanceof ArrayType)
                .sorted(stable)
                .filter(array -> arraysOfType.merge(array.getType(), 1, Integer::sum) <= 2)
                .forEach(candidates::add);
        final Predicate<Obj> drawnFirst = object -> LambdaAnalysis.isLambdaObj(object)
                || object.getType().getName().startsWith("java.io.Serializable")
                || object.getType().getName().startsWith("fixture.");
        final List<Obj> drawn =
                new ArrayList<>(candidates.stream().filter(drawnFirst).toList());
        drawn.addAll(candidates.stream().filter(drawnFirst.negate()).limit(30).toList());
        return drawn;
    }

    /** The lambda object of the same creation, typed by the functional interface as before the lambda classes. */
    private static Obj untyped(final Obj lambda) {
        return withType(
                (MockObj) lambda,
                ((Invoke) ((MockObj) lambda).getAllocation()).getInvokeExp().getType());
    }

    private static Obj withType(final MockObj lambda, final Type type) {
        return new MockObj(
                lambda.getDescriptor(),
                lambda.getAllocation(),
                type,
                lambda.getContainerMethod().orElse(null),
                true);
    }

    private static Obj serializableLambda(final LambdaInterfaceCasts casts) {
        final ClassType serializable = World.get().getTypeSystem().getClassType("java.io.Serializable");
        return lambdaObjects().stream()
                .filter(lambda -> implementsInterface(lambda, serializable))
                .filter(lambda -> casts.passes(untyped(lambda), serializable))
                .findFirst()
                .orElseThrow();
    }

    /** The lambda object typed by the lambda class that declares exactly the interfaces. */
    private static Obj lambdaOf(final ClassType... interfaces) {
        final Set<JClass> declared =
                Arrays.stream(interfaces).map(ClassType::getJClass).collect(Collectors.toSet());
        return lambdaObjects().stream()
                .filter(lambda -> lambda.getType() instanceof ClassType classType
                        && LambdaAnalysis.isLambdaClass(classType.getJClass())
                        && Set.copyOf(classType.getJClass().getInterfaces()).equals(declared))
                .findFirst()
                .orElseThrow();
    }

    /** The lambda objects whose creations add an interface: typed without it, they may pass beyond that type. */
    private static List<Obj> addingLambdas() {
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(World.get().getTypeSystem());
        return lambdaObjects().stream()
                .filter(lambda -> casts.mayPassBeyondType(untyped(lambda)))
                .toList();
    }

    private static boolean implementsInterface(final Obj lambda, final ClassType type) {
        return lambda.getType() instanceof ClassType classType
                && LambdaAnalysis.isLambdaClass(classType.getJClass())
                && classType.getJClass().getInterfaces().contains(type.getJClass());
    }

    /** The lambda objects of the last analysis (the profile's context selector). */
    private static List<Obj> lambdaObjects() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        return result.getObjects().stream().filter(LambdaAnalysis::isLambdaObj).toList();
    }

    private static List<String> signatures(final List<JMethod> methods) {
        return methods.stream().map(JMethod::getSignature).toList();
    }
}
