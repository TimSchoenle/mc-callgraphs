package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;

/**
 * Option {@code unsafe-offset-universe} of {@link VarHandlePlugin} (with {@code unsafe-sun-misc-offsets}, whose
 * premise field-offsets-have-a-field and pin it rests on): a coarse {@code sun.misc.Unsafe} access reaches only the fields that a reached
 * {@code objectFieldOffset}, {@code staticFieldOffset} or {@code staticFieldBase} call names by its constants or by the
 * row of its method, read from the bytecode and never from the objects its argument holds, and array elements. The
 * fixture's coarse store has a base that holds a {@code Class}, a {@code Throwable}, a {@code Foo} and an
 * {@code Other}; the one early offset site names {@code Foo.bar}, and a second site, naming {@code Foo.baz}, is reached
 * only through a task loaded from {@code Foo.bar} that the coarse store filled, so the universe grows after the store
 * was applied. Without the rule the store reaches {@code Throwable.backtrace}, {@code Class.signers} and
 * {@code Other.o}; with it only {@code Foo.bar} and {@code Foo.baz}. A run with an offset site that names its field by
 * no constants and has no row is refused; a site whose constants name no field of the world makes the rule stand down
 * to the model without it. An object none of whose fields is in the universe gets no summary until one joins
 * ({@link #LAZY}): the accesses applied on it before reach and leave a field of it that joins later, and every field at
 * stand-down.
 */
@SlowTest
class UnsafeOffsetUniverseGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Foo { Object bar; Object baz; }

            final class Other { Object o; }

            final class Late implements Task {
                public void run() {
                    try {
                        Driver.offset = Driver.unsafe.objectFieldOffset(Foo.class.getDeclaredField("baz"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) throws Exception {
                    offset = unsafe.objectFieldOffset(Foo.class.getDeclaredField("bar"));
                    Foo foo = new Foo();
                    store(Driver.class, new Stored());
                    store(new Throwable(), new Object[0]);
                    store(foo, new Late());
                    store(new Other(), null);
                    ((Task) foo.bar).run();
                    UNKNOWN
                    server();
                }

                UNREAD_SITE

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * JOML's shape of a read site ({@code MemUtil$MemUtilInternalUnsafe#findBufferAddress}): {@code jdk.internal.misc}
     * {@code objectFieldOffset(Class, String)} of a constant name and a class by the {@code class$} pattern, which the
     * analysis does not read as a constant. The row of {@code pinnedOffset} in the test list of read sites names the
     * field ({@code fixture.Holder#ref}).
     */
    private static final String PINNED = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Holder { Object ref; Object other; }

            public final class Driver {
                static Unsafe unsafe;
                static jdk.internal.misc.Unsafe internal;
                static long offset;
                static Class<?> class$0;

                public static void main(String[] args) throws Exception {
                    offset = pinnedOffset();
                    store(new Holder(), new Stored());
                    server();
                }

                static long pinnedOffset() throws Exception {
                    return internal.objectFieldOffset(
                            class$0 != null ? class$0 : (class$0 = class$("fixture.Holder")), "ref");
                }

                static Class<?> class$(String name) throws Exception {
                    return Class.forName(name);
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * JOML's shape of the {@code sun.misc} read site ({@code MemUtil$MemUtilUnsafe#findBufferAddress}): the
     * {@code Field} form, the {@code Field} from the program's own helper {@code getDeclaredField(Class, String)}, which
     * walks the superclasses, called with a class by the {@code class$} pattern and a constant name. The helper is also
     * called with a name the analysis cannot read, so its lookup's result (one object for every caller) holds a
     * {@code Field} of a class the analysis cannot name, as JOML's does. METHOD is
     * {@code pinnedHelper}, whose row in the test list of read sites names the field ({@code fixture.Base#ref}) and one
     * no {@code Field} object of the program names ({@code fixture.Extra#e}, so the row's own fields are seen), or
     * {@code unreadHelper}, which has no row. The method also has a site whose constants name {@code fixture.Named#n},
     * which the row does not name: it joins the universe beside the row's fields. The row also names two constants of
     * {@code fixture.Base}, as JOML's rows do; the bytecode of the site names none.
     */
    private static final String HELPER = """
            package fixture;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            class Base { private static final long serialVersionUID = 1L; static final int SIZE = 8; Object ref; }

            final class Holder extends Base { Object other; }

            final class Extra { Object e; }

            final class Named { Object n; }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;
                static long named;
                static Class<?> class$0;

                public static void main(String[] args) throws Exception {
                    offset = METHOD();
                    if (args.length > 1) {
                        getDeclaredField(Holder.class, args[1]);
                    }
                    store(new Holder(), new Stored());
                    store(new Extra(), new Stored());
                    store(new Named(), new Stored());
                    server();
                }

                static long METHOD() throws Exception {
                    named = unsafe.objectFieldOffset(Named.class.getDeclaredField("n"));
                    return unsafe.objectFieldOffset(getDeclaredField(
                            class$0 != null ? class$0 : (class$0 = class$("fixture.Holder")), "ref"));
                }

                static Field getDeclaredField(Class<?> root, String fieldName) throws NoSuchFieldException {
                    Class<?> type = root;
                    do {
                        try {
                            return type.getDeclaredField(fieldName);
                        } catch (NoSuchFieldException | SecurityException e) {
                            type = type.getSuperclass();
                        }
                    } while (type != null);
                    throw new NoSuchFieldException(fieldName + " does not exist in " + root.getName());
                }

                static Class<?> class$(String name) throws Exception {
                    return Class.forName(name);
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * LWJGL's shape of an offset site ({@code MemoryBackendUnsafe#getFieldOffset(Class, Class, LongPredicate)}): the
     * {@code Field} of {@code getDeclaredFields()} of a container class and its superclasses, kept when its type is
     * assignable from a field type, the container class {@code getClass()} of a value its callers pass on (one caller
     * passes {@code int.class} as the field type, one {@code getClass()} of a value). The lookup is in a helper
     * ({@code METHODFields}) that is also called on a class the analysis cannot name, so its result (one array for every
     * caller) holds a {@code Field} of such a class and the site meets it, as LWJGL's does through the shared
     * flows of the 26.3 class path. METHOD is {@code lwjgl}, whose row
     * in the test list of read sites names every field of {@code fixture.Box}, its subclasses and superclasses (so
     * {@code fixture.SubBox#extra}, which no {@code Field} object of the program names) and marks the site's callers,
     * whose rows pin their code; or {@code unreadLwjgl}, which has no row.
     */
    private static final String LWJGL = """
            package fixture;

            import java.lang.reflect.Field;
            import java.lang.reflect.Modifier;
            import java.util.function.LongPredicate;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            class Box { Object ref; int mark; }

            final class SubBox extends Box { Object extra; }

            final class Extra { Object e; }

            final class Any implements LongPredicate { public boolean test(long value) { return true; } }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) throws Exception {
                    Box box = new Box();
                    offset = METHODOffsetObject(box, new Stored());
                    METHODOffsetInt(box);
                    if (args.length > 1) {
                        METHODFields(Class.forName(args[1]));
                    }
                    store(box, new Stored());
                    store(new SubBox(), new Stored());
                    store(new Extra(), new Stored());
                    server();
                }

                static long METHODOffsetInt(Object container) {
                    return METHODOffset(container.getClass(), int.class, new Any());
                }

                static long METHODOffsetObject(Object container, Object value) {
                    return METHODOffset(container.getClass(), value.getClass(), new Any());
                }

                static long METHODOffset(Class<?> containerType, Class<?> fieldType, LongPredicate predicate) {
                    Class<?> type = containerType;
                    while (type != Object.class) {
                        for (Field field : METHODFields(type)) {
                            if (field.getType().isAssignableFrom(fieldType)
                                    && !Modifier.isStatic(field.getModifiers())
                                    && !field.isSynthetic()) {
                                long found = unsafe.objectFieldOffset(field);
                                if (predicate.test(found)) {
                                    return found;
                                }
                            }
                        }
                        type = type.getSuperclass();
                    }
                    throw new IllegalStateException();
                }

                static Field[] METHODFields(Class<?> type) {
                    return type.getDeclaredFields();
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /** The offset site of {@link #FIXTURE} that names its field by no constants and has no row (the unknown run). */
    private static final String UNREAD_SITE = """
            static void unknown(String name) throws Exception {
                Field field = Class.forName(name).getDeclaredFields()[0];
                offset = unsafe.objectFieldOffset(field);
            }
            """;

    /**
     * Netty's shape of a constant site ({@code PlatformDependent0$3#run}): an offset site that names its field
     * by constants ({@code Foo.bar}) while its argument also holds {@code Field} objects that are not that field, as
     * the analysed JDK's reflection hands them to every {@code Field} lookup; the program also holds the {@code Field}
     * of {@code Other.o} in a static field. The universe takes the constant field only. NAME is {@code bar}, or
     * {@code missing}, a field {@code Foo} does not declare, so the constants name no field of the world.
     */
    private static final String FOREIGN = """
            package fixture;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Foo { Object bar; Object other; }

            final class Other { Object o; }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;
                static Field foreign;

                public static void main(String[] args) throws Exception {
                    foreign = Other.class.getDeclaredField("o");
                    offset = unsafe.objectFieldOffset(Foo.class.getDeclaredField("NAME"));
                    store(new Foo(), new Stored());
                    store(new Other(), new Stored());
                    server();
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * One coarse store and one coarse load on a base that holds a {@code Foo}, whose field {@code bar} is in the universe
     * from the start, and a {@code Lazy} and an {@code Other}, none of whose fields is: each access is applied on the
     * three together (the base is loaded from one array). {@code Lazy.l} and {@code Other.o} also hold a marker object
     * stored by plain code, which the coarse load ({@code Driver.loaded}) gets only from a field of the universe or
     * after the stand-down. The task {@code Late}, loaded from {@code Foo.bar} that the store filled,
     * reaches a constant site of {@code Lazy.NAME}: NAME is {@code l}, so {@code Lazy.l} joins the universe after the
     * store was applied on its object, or {@code missing}, a field {@code Lazy} does not declare, so the rule stands
     * down then.
     */
    private static final String LAZY = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Foo { Object bar; }

            final class Lazy { Object l; }

            final class Other { Object o; }

            final class LazyMarker { }

            final class OtherMarker { }

            final class Late implements Task {
                public void run() {
                    try {
                        Driver.offset = Driver.unsafe.objectFieldOffset(Lazy.class.getDeclaredField("NAME"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;
                static Object loaded;

                public static void main(String[] args) throws Exception {
                    offset = unsafe.objectFieldOffset(Foo.class.getDeclaredField("bar"));
                    Foo foo = new Foo();
                    Lazy lazy = new Lazy();
                    lazy.l = new LazyMarker();
                    Other other = new Other();
                    other.o = new OtherMarker();
                    Object[] bases = { foo, lazy, other };
                    Object[] values = { new Stored(), new Late() };
                    store(bases[0], values[0]);
                    loaded = load(bases[0]);
                    ((Task) foo.bar).run();
                    server();
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Object load(Object base) {
                    return unsafe.getObject(base, offset);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * An open static field base ({@code sun.misc.Unsafe#staticFieldBase} reached by reflection) of a {@code Field} of
     * a class the analysis cannot name: the name of two lookups is one variable that holds no constant, and only the
     * second lookup's {@code Field} reaches the base, so the base stands for every class only when the second lookup
     * of that variable is watched too. The store through the base then reaches {@code Holder.s}. The reflective call
     * needs a receiver, so {@code main} gives {@code unsafe} the object {@code getUnsafe} returns.
     */
    private static final String STATICS = """
            package fixture;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Foo { Object bar; }

            final class Holder { static Object s; }

            final class Other { static Object t; }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;
                static Field first;

                public static void main(String[] args) throws Exception {
                    unsafe = Unsafe.getUnsafe();
                    offset = unsafe.objectFieldOffset(Foo.class.getDeclaredField("bar"));
                    statics(args[0]);
                    server();
                }

                static void statics(String name) throws Exception {
                    first = Other.class.getDeclaredField(name);
                    Field second = Holder.class.getDeclaredField(name);
                    Method base = Unsafe.class.getMethod("staticFieldBase", Field.class);
                    store(base.invoke(unsafe, second), new Stored());
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;reflection-members:true;";

    private static final String SUN_MISC = "unsafe-sun-misc-offsets:true;";

    private static final String UNIVERSE = "unsafe-offset-universe:true;";

    private static final String STAND_DOWN = "unsafe-offset-universe stands down";

    private static final String STORED = "fixture.Stored";

    private static final String ARRAY = "java.lang.Object[]";

    private static final String BAR = "fixture.Foo#bar";
    private static final String BAZ = "fixture.Foo#baz";
    private static final String OTHER = "fixture.Other#o";
    private static final String BACKTRACE = "java.lang.Throwable#backtrace";
    private static final String SIGNERS = "java.lang.Class#signers";
    private static final String ENUM_CONSTANTS = "java.lang.Class#enumConstants";
    private static final String CLASS_DATA = "java.lang.Class#classData";

    private static final String LATE = "fixture.Late";
    private static final String FOO = "fixture.Foo";
    private static final String DRIVER = "fixture.Driver";
    private static final String LOADED = "loaded";
    private static final String LAZY_MARKER = "fixture.LazyMarker";
    private static final String OTHER_MARKER = "fixture.OtherMarker";
    private static final String LAZY_FIELD = "fixture.Lazy#l";
    private static final String LAZY_TYPE = "fixture.Lazy";
    private static final String OTHER_TYPE = "fixture.Other";

    /** The descriptions of the universe summaries of {@link VarHandlePlugin}. */
    private static final String STORED_SUMMARY = "CoarseUniverseStoredSummary";

    private static final String LOADED_SUMMARY = "CoarseUniverseLoadedSummary";

    @TempDir
    static Path root;

    /** P5 alone: the model without the rule. */
    private static Map<String, Set<String>> sunMisc = Map.of();

    /** P5 and the rule. */
    private static Map<String, Set<String>> universe = Map.of();

    /** The rule without P5. */
    private static Map<String, Set<String>> alone = Map.of();

    /** P5 and the rule on the fixture with an offset site that has no row and whose bytecode does not tell the field. */
    private static Map<String, Set<String>> wide = Map.of();

    private static final List<String> wideLines = new ArrayList<>();

    private static final List<String> universeLines = new ArrayList<>();
    private static final List<String> aloneLines = new ArrayList<>();

    /** P5 and the rule on the fixture of JOML's read site shape. */
    private static Map<String, Set<String>> pinned = Map.of();

    private static final List<String> pinnedLines = new ArrayList<>();

    /** P5 and the rule on the fixture of JOML's {@code sun.misc} read site shape with its row, and without one. */
    private static Map<String, Set<String>> helper = Map.of();

    private static final List<String> helperLines = new ArrayList<>();
    private static Map<String, Set<String>> unreadHelper = Map.of();
    private static final List<String> unreadHelperLines = new ArrayList<>();

    /** P5 and the rule on the fixture of LWJGL's offset site shape with its rows, and without any. */
    private static Map<String, Set<String>> lwjgl = Map.of();

    private static final List<String> lwjglLines = new ArrayList<>();
    private static Map<String, Set<String>> unreadLwjgl = Map.of();
    private static final List<String> unreadLwjglLines = new ArrayList<>();

    /** P5 and the rule on the fixture of netty's constant site shape, its field's name and one Foo does not declare. */
    private static Map<String, Set<String>> foreign = Map.of();

    private static Map<String, Set<String>> missing = Map.of();

    private static final List<String> foreignLines = new ArrayList<>();
    private static final List<String> missingLines = new ArrayList<>();

    /** The objects the argument of the constant site of {@link #FOREIGN} holds. */
    private static List<String> foreignArgument = List.of();

    /** P5 and the rule on {@link #LAZY} with {@code Lazy.l} joining late, and with the late site standing down. */
    private static Map<String, Set<String>> lazy = Map.of();

    private static Map<String, Set<String>> lazyDown = Map.of();

    private static final List<String> lazyLines = new ArrayList<>();
    private static final List<String> lazyDownLines = new ArrayList<>();

    /** The classes of the objects with a universe stored summary in each of the two runs of {@link #LAZY}. */
    private static Set<String> lazyStored = Set.of();

    private static Set<String> lazyDownStored = Set.of();

    /** The classes of the objects with a universe loaded summary in each of the two runs of {@link #LAZY}. */
    private static Set<String> lazyLoaded = Set.of();

    private static Set<String> lazyDownLoaded = Set.of();

    /** The types of the objects the coarse load of {@link #LAZY} gets ({@code Driver.loaded}) in each of its runs. */
    private static Set<String> lazyGot = Set.of();

    private static Set<String> lazyDownGot = Set.of();

    private static Map<String, List<String>> lazyTold = Map.of();

    private static Map<String, List<String>> lazyDownTold = Map.of();

    /** P5 and the rule on {@link #STATICS}: the types of the objects {@code Holder.s} holds. */
    private static Set<String> staticsHeld = Set.of();

    private static final List<String> staticsLines = new ArrayList<>();

    /** The field whose offset nobody obtains is told at both accesses; a rule that stands down keeps nothing out. */
    @Test
    void theFieldsOutsideTheUniverseAreTold() {
        assertThat(lazyTold)
                .isEqualTo(Map.of(
                        "<fixture.Driver: void store(java.lang.Object,java.lang.Object)>",
                        List.of("<fixture.Other: java.lang.Object o>"),
                        "<fixture.Driver: java.lang.Object load(java.lang.Object)>",
                        List.of("<fixture.Other: java.lang.Object o>")));
        assertThat(lazyDownTold).isEmpty();
    }

    @BeforeAll
    static void analyse() throws IOException {
        Summaries.forget();
        lazy = run(
                VarHandleGraphTest.compile(root.resolve("source-lazy"), "fixture", LAZY.replace("NAME", "l")),
                "lazy",
                SUN_MISC + UNIVERSE,
                Summaries.class.getName() + ",",
                lazyLines);
        lazyStored = Summaries.of(STORED_SUMMARY);
        lazyLoaded = Summaries.of(LOADED_SUMMARY);
        lazyGot = staticField(DRIVER, LOADED);
        lazyTold = PremiseRowsTest.told("unsafe-offset-universe");
        Summaries.forget();
        lazyDown = run(
                VarHandleGraphTest.compile(
                        root.resolve("source-lazy-down"), "fixture", LAZY.replace("NAME", "missing")),
                "lazy-down",
                SUN_MISC + UNIVERSE,
                Summaries.class.getName() + ",",
                lazyDownLines);
        lazyDownStored = Summaries.of(STORED_SUMMARY);
        lazyDownLoaded = Summaries.of(LOADED_SUMMARY);
        lazyDownGot = staticField(DRIVER, LOADED);
        lazyDownTold = PremiseRowsTest.told("unsafe-offset-universe");
        Summaries.forget();
        run(
                VarHandleGraphTest.compile(root.resolve("source-statics"), "fixture", STATICS),
                "statics",
                SUN_MISC + UNIVERSE,
                staticsLines);
        staticsHeld = staticField("fixture.Holder", "s");
        foreign = run(
                VarHandleGraphTest.compile(root.resolve("source-foreign"), "fixture", FOREIGN.replace("NAME", "bar")),
                "foreign",
                SUN_MISC + UNIVERSE,
                ForeignFields.class.getName() + ",",
                foreignLines);
        foreignArgument = offsetArgument();
        missing = run(
                VarHandleGraphTest.compile(
                        root.resolve("source-missing"), "fixture", FOREIGN.replace("NAME", "missing")),
                "missing",
                SUN_MISC + UNIVERSE,
                missingLines);
        lwjgl = run(
                VarHandleGraphTest.compile(root.resolve("source-lwjgl"), "fixture", LWJGL.replace("METHOD", "lwjgl")),
                "lwjgl",
                SUN_MISC + UNIVERSE,
                lwjglLines);
        unreadLwjgl = run(
                VarHandleGraphTest.compile(
                        root.resolve("source-unread-lwjgl"), "fixture", LWJGL.replace("METHOD", "unreadLwjgl")),
                "unread-lwjgl",
                SUN_MISC + UNIVERSE,
                unreadLwjglLines);
        helper = run(
                VarHandleGraphTest.compile(
                        root.resolve("source-helper"), "fixture", HELPER.replace("METHOD", "pinnedHelper")),
                "helper",
                SUN_MISC + UNIVERSE,
                helperLines);
        unreadHelper = run(
                VarHandleGraphTest.compile(
                        root.resolve("source-unread"), "fixture", HELPER.replace("METHOD", "unreadHelper")),
                "unread",
                SUN_MISC + UNIVERSE,
                unreadHelperLines);
        final Path joml = VarHandleGraphTest.compile(
                root.resolve("source-pinned"),
                "fixture",
                PINNED,
                "--add-exports",
                "java.base/jdk.internal.misc=ALL-UNNAMED");
        pinned = run(joml, "pinned", SUN_MISC + UNIVERSE, pinnedLines);
        final Path plain = VarHandleGraphTest.compile(
                root.resolve("source-plain"),
                "fixture",
                FIXTURE.replace("UNREAD_SITE", "").replace("UNKNOWN", ""));
        final Path withUnknown = VarHandleGraphTest.compile(
                root.resolve("source-unknown"),
                "fixture",
                FIXTURE.replace("UNREAD_SITE", UNREAD_SITE).replace("UNKNOWN", "unknown(args[0]);"));
        sunMisc = run(plain, "sun-misc", SUN_MISC, new ArrayList<>());
        universe = run(plain, "universe", SUN_MISC + UNIVERSE, universeLines);
        alone = run(plain, "alone", UNIVERSE, aloneLines);
        wide = run(withUnknown, "unknown", SUN_MISC + UNIVERSE, wideLines);
    }

    /** The objects the argument of the offset call in {@code Driver#main} holds, as texts. */
    private static List<String> offsetArgument() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final JClass driver =
                Objects.requireNonNull(World.get().getClassHierarchy().getClass("fixture.Driver"));
        final JMethod main = Objects.requireNonNull(driver.getDeclaredMethod("main"));
        final List<String> held = new ArrayList<>();
        for (final Stmt stmt : main.getIR().getStmts()) {
            if (stmt instanceof Invoke invoke && invoke.getMethodRef().getName().equals("objectFieldOffset")) {
                result.getPointsToSet(invoke.getInvokeExp().getArg(0)).forEach(object -> held.add(object.toString()));
            }
        }
        return held;
    }

    /** Analyses a fixture and reads the fields of the objects of the coarse store's base. */
    private static Map<String, Set<String>> run(
            final Path jar, final String name, final String rules, final List<String> lines) throws IOException {
        return run(jar, name, rules, "", lines);
    }

    /**
     * Analyses a fixture with further plugins (class names each followed by a comma, run first) and reads the fields of
     * the objects of the coarse store's base.
     */
    private static Map<String, Set<String>> run(
            final Path jar, final String name, final String rules, final String plugins, final List<String> lines)
            throws IOException {
        final String withPlugins = ObjectMethodsGraphTest.modulePlugins().replace("plugins:[", "plugins:[" + plugins);
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(lines::add);
        try {
            CallGraphRun.analyse(
                    root.resolve(name),
                    root.resolve("work-" + name),
                    jar,
                    List.of(),
                    "fixture.Driver",
                    List.of(),
                    List.of(),
                    List.of(),
                    OPTIONS + rules + withPlugins,
                    "fixture/Driver#server()Lfixture/Driver$Server;",
                    List.of("client fixture", "format 1"));
        } finally {
            VarHandlePlugin.divertDiagnostics(previous);
        }
        return baseFields();
    }

    /**
     * Per field of an object of the base of {@code Driver#store} ({@code Type#field}), the types of the objects it
     * holds.
     */
    private static Map<String, Set<String>> baseFields() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final JClass driver = Objects.requireNonNull(hierarchy.getClass("fixture.Driver"));
        final JMethod store = Objects.requireNonNull(driver.getDeclaredMethod("store"));
        final Var base = store.getIR().getParam(0);
        final Map<String, Set<String>> fields = new TreeMap<>();
        for (final var object : result.getPointsToSet(base)) {
            final JClass type = hierarchy.getClass(object.getType().getName());
            for (JClass current = type; current != null; current = current.getSuperClass()) {
                for (final JField field : current.getDeclaredFields()) {
                    if (field.isStatic()) {
                        continue;
                    }
                    final Set<String> held =
                            fields.computeIfAbsent(current.getName() + "#" + field.getName(), key -> new TreeSet<>());
                    result.getPointsToSet(object, field)
                            .forEach(value -> held.add(value.getType().getName()));
                }
            }
        }
        return fields;
    }

    /** The types of the objects a static field holds. */
    private static Set<String> staticField(final String owner, final String name) {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final JClass type =
                Objects.requireNonNull(World.get().getClassHierarchy().getClass(owner));
        final JField field = Objects.requireNonNull(type.getDeclaredField(name));
        final Set<String> held = new TreeSet<>();
        result.getPointsToSet(field).forEach(value -> held.add(value.getType().getName()));
        return held;
    }

    @Test
    void anObjectNoFieldOfWhichJoinsTheUniverseGetsNoSummaryAndItsFieldsTakeNoFlow() {
        assertThat(lazyLines).noneMatch(line -> line.contains(STAND_DOWN));
        // Foo from the start, Lazy when Lazy.l joins; Other, no field of which joins, none.
        assertThat(lazyStored).containsExactly(FOO, LAZY_TYPE);
        assertThat(lazyLoaded).containsExactly(FOO, LAZY_TYPE);
        assertThat(lazy.get(BAR)).contains(STORED, LATE);
        assertThat(lazy.get(OTHER)).containsExactly(OTHER_MARKER);
        assertThat(lazyGot).contains(STORED, LATE).doesNotContain(OTHER_MARKER);
    }

    @Test
    void aFieldThatJoinsTheUniverseLaterTakesTheAccessesAppliedBeforeOnAnObjectWithoutSummary() {
        assertThat(lazy.get(LAZY_FIELD)).contains(STORED, LATE, LAZY_MARKER);
        assertThat(lazyGot).contains(LAZY_MARKER);
    }

    @Test
    void aStandDownLinksTheAccessesAppliedOnObjectsWithoutSummaryToEveryField() {
        assertThat(lazyDownLines)
                .anyMatch(line -> line.contains(STAND_DOWN) && line.contains("neither its constants nor a row"));
        assertThat(lazyDownStored).containsExactly(FOO, LAZY_TYPE, OTHER_TYPE);
        assertThat(lazyDownLoaded).containsExactly(FOO, LAZY_TYPE, OTHER_TYPE);
        assertThat(lazyDown.get(OTHER)).contains(STORED, LATE, OTHER_MARKER);
        assertThat(lazyDown.get(LAZY_FIELD)).contains(STORED, LATE, LAZY_MARKER);
        assertThat(lazyDown.get(BAR)).contains(STORED, LATE);
        assertThat(lazyDownGot).contains(STORED, LATE, LAZY_MARKER, OTHER_MARKER);
    }

    @Test
    void anOpenStaticFieldBaseOfTheSecondLookupOfAVariableWithAnUnknownFieldStandsForEveryClass() {
        assertThat(staticsLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(staticsHeld).contains(STORED);
    }

    @Test
    void withoutTheRuleTheStoreReachesTheJvmFieldsAndEveryOtherField() {
        assertThat(sunMisc.get(BACKTRACE)).contains(STORED, ARRAY);
        assertThat(sunMisc.get(SIGNERS)).contains(ARRAY);
        assertThat(sunMisc.get(OTHER)).contains(STORED);
        assertThat(sunMisc.get(BAR)).contains(STORED);
    }

    @Test
    void theNamedFieldIsFilled() {
        assertThat(universe.get(BAR)).contains(STORED, ARRAY, "fixture.Late");
    }

    @Test
    void aFieldWhoseSiteIsReachedLaterWidensTheUniverse() {
        assertThat(universe.get(BAZ)).contains(STORED, ARRAY);
    }

    @Test
    void noFieldOutsideTheUniverseIsReached() {
        assertThat(universe.get(BACKTRACE)).isEmpty();
        assertThat(universe.get(SIGNERS)).isEmpty();
        assertThat(universe.get(ENUM_CONSTANTS)).isEmpty();
        assertThat(universe.get(CLASS_DATA)).isEmpty();
        assertThat(universe.get(OTHER)).isEmpty();
        assertThat(universeLines).noneMatch(line -> line.contains(STAND_DOWN));
    }

    @Test
    void withoutTheSunMiscOptionTheRuleStandsDown() {
        assertThat(aloneLines).anyMatch(line -> line.contains(STAND_DOWN));
        assertThat(alone.get(OTHER)).contains(STORED);
        assertThat(alone.get(BACKTRACE)).contains(STORED);
    }

    @Test
    void anOffsetSiteWhoseBytecodeDoesNotTellTheFieldLetsEveryFieldIn() {
        assertThat(wideLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(wide.get(BAR)).containsAll(universe.get(BAR));
        assertThat(wide.get(BAZ)).containsAll(universe.get(BAZ));
        assertThat(wide.get(OTHER)).contains(STORED);
        assertThat(wide.get(BACKTRACE)).contains(STORED);
    }

    @Test
    void aConstantSiteWhoseArgumentAlsoHoldsOtherFieldObjectsAddsOnlyItsConstantField() {
        // The premise of the fixture: the argument also holds the Field of Other.o and one that names no member.
        assertThat(foreignArgument)
                .anyMatch(text -> text.contains("<fixture.Other: java.lang.Object o>"))
                .anyMatch(text -> text.contains("ForeignFieldCopy"));
        assertThat(foreignLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(foreign.get(BAR)).contains(STORED);
        assertThat(foreign.get("fixture.Foo#other")).isEmpty();
        assertThat(foreign.get(OTHER)).isEmpty();
    }

    @Test
    void aSiteWhoseConstantsNameNoFieldOfTheWorldStandsDown() {
        assertThat(missingLines)
                .anyMatch(line -> line.contains(STAND_DOWN) && line.contains("neither its constants nor a row"));
        assertThat(missing.get(OTHER)).contains(STORED);
    }

    @Test
    void aReadSiteWhoseRowNamesTheFieldAddsItAndDoesNotStandDown() {
        assertThat(pinnedLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(pinned.get("fixture.Holder#ref")).contains(STORED);
        assertThat(pinned.get("fixture.Holder#other")).isEmpty();
    }

    @Test
    void aFieldOfAnUnknownClassAtAReadSiteWhoseRowNamesTheFieldAddsItAndDoesNotStandDown() {
        assertThat(helperLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(helper.get("fixture.Base#ref")).contains(STORED);
        assertThat(helper.get("fixture.Extra#e")).contains(STORED);
        assertThat(helper.get("fixture.Holder#other")).isEmpty();
    }

    @Test
    void aSiteNamedByItsConstantsInAMethodWithARowAddsItsFieldBesideTheRows() {
        assertThat(helper.get("fixture.Named#n")).contains(STORED);
    }

    @Test
    void withoutARowTheSameFieldsAreReadFromTheBytecode() {
        assertThat(unreadHelperLines).noneMatch(line -> line.contains(STAND_DOWN));
        // No Field object of the program names this field; only the row does.
        assertThat(unreadHelper.get("fixture.Extra#e")).isEmpty();
        final Map<String, Set<String>> ofTheRow = new TreeMap<>(helper);
        ofTheRow.put("fixture.Extra#e", Set.of());
        assertThat(unreadHelper).isEqualTo(ofTheRow);
    }

    @Test
    void aFieldOfAnUnknownClassAtASiteWhoseRowNamesTheFieldsOfItsCallersClassesAddsThemAndDoesNotStandDown() {
        assertThat(lwjglLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(lwjgl.get("fixture.Box#ref")).contains(STORED);
        assertThat(lwjgl.get("fixture.SubBox#extra")).contains(STORED);
        assertThat(lwjgl.get("fixture.Extra#e")).isEmpty();
    }

    @Test
    void anLwjglShapedSiteGivesTheSameFieldsWithoutARow() {
        assertThat(unreadLwjglLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(unreadLwjgl).isEqualTo(lwjgl);
    }

    @Test
    void theOptionIsTakenOutOfTheAnalysisOptions() {
        assertThat(CallGraphRun.taieOptions("cs:ci;unsafe-offset-universe:true"))
                .isEqualTo("cs:ci");
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;unsafe-offset-universe:true"))
                .containsExactly(CallGraphRun.UNSAFE_OFFSET_UNIVERSE_OPTION);
    }

    /** Keeps the solver of the last run it is a plugin of, so that a test reads the universe summaries it made. */
    public static final class Summaries implements Plugin {

        private static @Nullable Solver last;

        @Override
        public void setSolver(final Solver solver) {
            setLast(solver);
        }

        private static void setLast(final @Nullable Solver solver) {
            last = solver;
        }

        /** Forgets the solver of the last run, so that a run without this plugin is not read as one with it. */
        static void forget() {
            setLast(null);
        }

        /** The classes of the objects with a summary of a description in the last run. */
        static Set<String> of(final String description) {
            final Solver solver = Objects.requireNonNull(last, "a run with this plugin");
            final Set<String> types = new TreeSet<>();
            solver.getCSManager()
                    .mockPointers()
                    .filter(pointer -> pointer.getDescriptor().description().equals(description))
                    .forEach(pointer -> types.add(((CSObj) pointer.getAllocation())
                            .getObject()
                            .getType()
                            .getName()));
            return types;
        }
    }

    /**
     * Hands the argument of the constant offset site of {@link #FOREIGN}'s {@code Driver#main} {@code Field} objects
     * that are not its field, as the analysed JDK's reflection does in a whole program: every object of the
     * lookup of {@code Other.o}, whose {@code Field} the program keeps in a static field, and a {@code Field} that
     * names no member, as the JDK's {@code Field#copy} makes.
     */
    public static final class ForeignFields implements Plugin {

        private static final Descriptor COPY = () -> "ForeignFieldCopy";

        private @Nullable Solver solver;
        private @Nullable Var site;
        private @Nullable Var foreign;

        @Override
        public void setSolver(final Solver solver) {
            this.solver = solver;
        }

        @Override
        public void onStart() {
            final Solver current = Objects.requireNonNull(this.solver, "the analysis sets the solver first");
            final JClass driver = Objects.requireNonNull(current.getHierarchy().getClass("fixture.Driver"));
            final JMethod main = Objects.requireNonNull(driver.getDeclaredMethod("main"));
            final List<Invoke> invokes = main.getIR().invokes(false).toList();
            for (final Invoke invoke : invokes) {
                if (invoke.getMethodRef().getName().equals("objectFieldOffset")) {
                    this.site = invoke.getInvokeExp().getArg(0);
                }
            }
            final Var argument = Objects.requireNonNull(this.site, "the fixture has an offset site");
            for (final Invoke invoke : invokes) {
                final Var result = invoke.getResult();
                if (invoke.getMethodRef().getName().equals("getDeclaredField")
                        && result != null
                        && !result.equals(argument)) {
                    this.foreign = result;
                }
            }
            Objects.requireNonNull(this.foreign, "the fixture has a second lookup");
            final CSManager manager = current.getCSManager();
            final Context empty = current.getContextSelector().getEmptyContext();
            final ClassType fieldType = current.getTypeSystem().getClassType("java.lang.reflect.Field");
            final Obj copy = current.getHeapModel().getMockObj(COPY, main, fieldType, main);
            current.addPointsTo(manager.getCSVar(empty, argument), manager.getCSObj(empty, copy));
        }

        @Override
        public void onNewPointsToSet(final CSVar csVar, final PointsToSet pts) {
            final Var argument = this.site;
            if (argument != null && csVar.getVar().equals(this.foreign)) {
                final Solver current = Objects.requireNonNull(this.solver, "the analysis sets the solver first");
                current.addPointsTo(current.getCSManager().getCSVar(csVar.getContext(), argument), pts);
            }
        }
    }
}
