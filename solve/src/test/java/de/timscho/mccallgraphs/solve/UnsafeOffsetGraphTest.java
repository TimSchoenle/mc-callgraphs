package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code Unsafe} reference accesses whose offset {@link VarHandlePlugin} names: Tai-e with the module's own plugin list
 * on a fixture compiled in the test, only the fixture analysed. A field offset (a static final field stored from
 * {@code objectFieldOffset} of a named field) moves objects into and out of that field only, an offset derived from
 * {@code arrayBaseOffset} reaches array elements only, and an offset of unknown source keeps the coarse model and is
 * listed. Each access moves an object of its own class, so a call on a field read back has that class's method as a
 * target exactly when the access reaches the field.
 */
@SlowTest
class UnsafeOffsetGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }
            final class Other implements Task { public void run() { } }
            final class Element implements Task { public void run() { } }
            final class Unknown implements Task { public void run() { } }
            final class Inherited implements Task { public void run() { } }
            final class Merged implements Task { public void run() { } }
            final class SharedMerged implements Task { public void run() { } }
            final class SharedLocal implements Task { public void run() { } }
            final class SharedElement implements Task { public void run() { } }
            final class PairB implements Task { public void run() { } }
            final class PairA implements Task { public void run() { } }
            final class Reassigned implements Task { public void run() { } }
            final class ReassignedField implements Task { public void run() { } }
            final class FieldParam implements Task { public void run() { } }
            final class DeltaParam implements Task { public void run() { } }

            final class Pair {
                static final long B = Driver.flag ? Pair.A : Driver.opaque();
                static final long A = Driver.flag ? Pair.B : Driver.unsafe.arrayBaseOffset(Object[].class);
            }

            class Box {
                static final long A;

                static {
                    try {
                        A = Driver.unsafe.objectFieldOffset(Box.class.getDeclaredField("a"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }

                Task a;
                Task b;
            }

            final class SubBox extends Box { }

            final class Crate {
                Task c;
            }

            public final class Driver {
                static Unsafe unsafe;
                static boolean flag;
                static final long BASE = unsafe.arrayBaseOffset(Object[].class);
                static final long SCALE = unsafe.arrayIndexScale(Object[].class);

                public static void main(String[] args) {
                    run(args.length);
                    server();
                }

                static void run(int index) {
                    Box box = new Box();
                    box.b = new Other();
                    unsafe.putObject(box, Box.A, new Stored());
                    readA(box);
                    readB(box);
                    loadA(box);
                    Object[] array = new Object[1];
                    Object either = index == 0 ? array : box;
                    unsafe.putObject(either, BASE + index * SCALE, new Element());
                    readElement(array);
                    Crate crate = new Crate();
                    unknown(crate, index);
                    readC(crate);
                    SubBox sub = new SubBox();
                    unsafe.putObject(sub, Box.A, new Inherited());
                    readSubA(sub);
                    Crate mergedCrate = new Crate();
                    merged(mergedCrate, index, index == 1);
                    readMerged(mergedCrate);
                    Crate sharedCrate = new Crate();
                    sharedMerged(sharedCrate, index, index == 2);
                    readSharedMerged(sharedCrate);
                    Crate localCrate = new Crate();
                    sharedLocal(localCrate, index == 3);
                    readSharedLocal(localCrate);
                    Object[] sharedArray = new Object[1];
                    sharedElement(sharedArray, index, index == 4);
                    readSharedElement(sharedArray);
                    Crate first = new Crate();
                    Crate second = new Crate();
                    pair(first, second);
                    readPairB(first);
                    readPairA(second);
                    Crate reassignedCrate = new Crate();
                    reassigned(reassignedCrate, index, index == 5);
                    readReassigned(reassignedCrate);
                    Crate reassignedFieldCrate = new Crate();
                    reassignedField(reassignedFieldCrate, index, index == 6);
                    readReassignedField(reassignedFieldCrate);
                    Crate fieldParamCrate = new Crate();
                    try {
                        fieldParam(fieldParamCrate, Crate.class.getDeclaredField("c"), new FieldParam());
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                    readFieldParam(fieldParamCrate);
                    Crate deltaCrate = new Crate();
                    deltaParam(deltaCrate, index, index == 7);
                    readDeltaParam(deltaCrate);
                }

                static void deltaParam(Object crate, long delta, boolean flag) {
                    if (flag) {
                        delta = Box.A - BASE;
                    }
                    unsafe.putObject(crate, BASE + delta, new DeltaParam());
                }

                static void readDeltaParam(Crate crate) { crate.c.run(); }

                static void fieldParam(Object crate, java.lang.reflect.Field field, Object value) {
                    try {
                        if (field == null) {
                            field = Box.class.getDeclaredField("a");
                        }
                        unsafe.putObject(crate, unsafe.objectFieldOffset(field), value);
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }

                static void readFieldParam(Crate crate) { crate.c.run(); }

                static long opaque() { return System.nanoTime(); }

                static void sharedMerged(Object crate, long offset, boolean flag) {
                    long merged = flag ? offset * SCALE + BASE : offset;
                    unsafe.putObject(crate, merged, new SharedMerged());
                }

                static void sharedLocal(Object crate, boolean flag) {
                    long raw = opaque();
                    long merged = flag ? raw * SCALE + BASE : raw;
                    unsafe.putObject(crate, merged, new SharedLocal());
                }

                static void sharedElement(Object[] array, long index, boolean flag) {
                    long element = BASE + index * SCALE;
                    long shifted = flag ? element + SCALE : element;
                    unsafe.putObject(array, shifted, new SharedElement());
                }

                static void pair(Object first, Object second) {
                    unsafe.putObject(first, Pair.B, new PairB());
                    unsafe.putObject(second, Pair.A, new PairA());
                }

                static void reassigned(Object crate, long offset, boolean flag) {
                    if (flag) {
                        offset = BASE;
                    }
                    unsafe.putObject(crate, offset, new Reassigned());
                }

                static void reassignedField(Object crate, long offset, boolean flag) {
                    if (flag) {
                        offset = Box.A;
                    }
                    unsafe.putObject(crate, offset, new ReassignedField());
                }

                static void readSharedMerged(Crate crate) { crate.c.run(); }

                static void readSharedLocal(Crate crate) { crate.c.run(); }

                static void readSharedElement(Object[] array) { ((Task) array[0]).run(); }

                static void readPairB(Crate crate) { crate.c.run(); }

                static void readPairA(Crate crate) { crate.c.run(); }

                static void readReassigned(Crate crate) { crate.c.run(); }

                static void readReassignedField(Crate crate) { crate.c.run(); }

                static void merged(Object crate, long offset, boolean flag) {
                    long merged = flag ? BASE + offset * SCALE : offset;
                    unsafe.putObject(crate, merged, new Merged());
                }

                static void readSubA(SubBox sub) { sub.a.run(); }

                static void readMerged(Crate crate) { crate.c.run(); }

                static void unknown(Object crate, long offset) { unsafe.putObject(crate, offset, new Unknown()); }

                static void readA(Box box) { box.a.run(); }

                static void readB(Box box) { box.b.run(); }

                static void loadA(Box box) { ((Task) unsafe.getObject(box, Box.A)).run(); }

                static void readElement(Object[] array) { ((Task) array[0]).run(); }

                static void readC(Crate crate) { crate.c.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String STORED = "fixture/Stored#run()V";
    private static final String OTHER = "fixture/Other#run()V";
    private static final String ELEMENT = "fixture/Element#run()V";
    private static final String UNKNOWN = "fixture/Unknown#run()V";
    private static final String INHERITED = "fixture/Inherited#run()V";
    private static final String MERGED = "fixture/Merged#run()V";
    private static final String CRATE = "(Lfixture/Crate;)V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static List<String> unresolved = List.of();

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
                "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = ObjectMethodsGraphTest.sites(out);
        unresolved = Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8);
    }

    @Test
    void aFieldOffsetStoreReachesItsFieldOnly() {
        assertThat(callees("fixture/Driver#readA(Lfixture/Box;)V")).containsExactly(STORED);
        assertThat(callees("fixture/Driver#readB(Lfixture/Box;)V")).containsExactly(OTHER);
    }

    @Test
    void aFieldOffsetLoadReturnsItsFieldsObjectsOnly() {
        assertThat(callees("fixture/Driver#loadA(Lfixture/Box;)V")).containsExactly(STORED);
    }

    @Test
    void anElementOffsetStoreReachesTheArrayElementsAndNoField() {
        assertThat(callees("fixture/Driver#readElement([Ljava/lang/Object;)V")).containsExactly(ELEMENT);
        assertThat(callees("fixture/Driver#readB(Lfixture/Box;)V")).doesNotContain(ELEMENT);
    }

    @Test
    void aFieldOffsetReachesTheInheritedFieldOfASubclassInstance() {
        assertThat(callees("fixture/Driver#readSubA(Lfixture/SubBox;)V")).containsExactly(INHERITED);
    }

    @Test
    void anOffsetMergedFromAnElementOffsetAndAnUnknownValueStaysCoarse() {
        assertThat(callees("fixture/Driver#readMerged(Lfixture/Crate;)V")).containsExactly(MERGED);
    }

    /**
     * The variable {@code offset} ({@code raw}) is met first inside the arithmetic with the base, then as the other
     * definition: it is traced again there (no element offset) instead of counting as a cycle.
     */
    @Test
    void anOffsetWhoseOtherDefinitionReusesAVariableOfItsArithmeticStaysCoarse() {
        assertThat(callees("fixture/Driver#readSharedMerged" + CRATE)).containsExactly("fixture/SharedMerged#run()V");
        assertThat(callees("fixture/Driver#readSharedLocal" + CRATE)).containsExactly("fixture/SharedLocal#run()V");
    }

    @Test
    void twoDefinitionsSharingADerivedVariableOfTheirArithmeticStayAnElementOffset() {
        assertThat(callees("fixture/Driver#readSharedElement([Ljava/lang/Object;)V"))
                .containsExactly("fixture/SharedElement#run()V");
    }

    /**
     * {@code Pair.A} is first traced while {@code Pair.B} is open, where its load of {@code Pair.B} is a cycle and its
     * base offset makes it derived; {@code Pair.B} then turns out no element offset, so {@code Pair.A} is neither.
     */
    @Test
    void aStaticFinalOffsetDecidedWhileAMutuallyDependentFieldWasOpenStaysCoarse() {
        assertThat(callees("fixture/Driver#readPairB" + CRATE)).containsExactly("fixture/PairB#run()V");
        assertThat(callees("fixture/Driver#readPairA" + CRATE)).containsExactly("fixture/PairA#run()V");
    }

    @Test
    void aParameterOffsetTheMethodAlsoAssignsStaysCoarse() {
        assertThat(callees("fixture/Driver#readReassigned" + CRATE)).containsExactly("fixture/Reassigned#run()V");
        assertThat(callees("fixture/Driver#readReassignedField" + CRATE))
                .containsExactly("fixture/ReassignedField#run()V");
    }

    /**
     * The {@code Field} parameter is assigned a lookup of {@code Box.a} only on one path; its value on entry (the
     * caller's {@code Crate.c}) is no definition, so the offset names no field and the store into {@code Crate.c} stays.
     */
    @Test
    void aFieldParameterTheMethodAlsoAssignsNamesNoField() {
        assertThat(callees("fixture/Driver#readFieldParam" + CRATE)).containsExactly("fixture/FieldParam#run()V");
    }

    /**
     * The {@code long} parameter added to the element base is assigned a field offset ({@code Box.A - BASE}) on one
     * path: that definition is traced although the parameter's value on entry is unknown, so the field offset among
     * its sources keeps the store coarse instead of elements only, and it reaches {@code Crate.c}.
     */
    @Test
    void anElementBasePlusAParameterTheMethodAssignsAFieldOffsetStaysCoarse() {
        assertThat(callees("fixture/Driver#readDeltaParam" + CRATE)).containsExactly("fixture/DeltaParam#run()V");
    }

    @Test
    void theOffsetsOfUnknownSourceStayCoarseAndAreTheOnlyListedAccesses() {
        assertThat(callees("fixture/Driver#readC(Lfixture/Crate;)V")).containsExactly(UNKNOWN);
        assertThat(unresolved.stream()
                        .filter(row -> row.split("\t", -1)[2].equals("varhandle"))
                        .filter(row -> row.startsWith("fixture/Driver#"))
                        .map(row -> row.substring(0, row.indexOf('(')))
                        .toList())
                .containsExactlyInAnyOrder(
                        "fixture/Driver#unknown",
                        "fixture/Driver#merged",
                        "fixture/Driver#sharedMerged",
                        "fixture/Driver#sharedLocal",
                        "fixture/Driver#pair",
                        "fixture/Driver#pair",
                        "fixture/Driver#reassigned",
                        "fixture/Driver#reassignedField",
                        "fixture/Driver#fieldParam",
                        "fixture/Driver#deltaParam");
    }

    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
