package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link UnsafeOffsetUses} on compiled fixtures: the {@code Field} forms of {@code sun.misc.Unsafe} are accepted; every
 * site of {@code jdk.internal.misc.Unsafe}, a lookup by name and a method handle constant must be read, by the jar, the
 * method and the digest of its code. For option {@code unsafe-offset-universe}, an offset call that names its field by
 * no constants loaded right before it must be in a method whose row names fields.
 */
class UnsafeOffsetUsesTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Field;
            import java.util.function.ToLongBiFunction;

            final class FieldForm {
                static long offset(sun.misc.Unsafe unsafe, Field field) {
                    return unsafe.objectFieldOffset(field);
                }
            }

            final class StaticForms {
                static Object base(sun.misc.Unsafe unsafe, Field field) {
                    return unsafe.staticFieldOffset(field) == 0 ? null : unsafe.staticFieldBase(field);
                }
            }

            final class ByName {
                Object held;

                static long offset(jdk.internal.misc.Unsafe unsafe) {
                    return unsafe.objectFieldOffset(ByName.class, "held");
                }
            }

            final class InternalField {
                static long offset(jdk.internal.misc.Unsafe unsafe, Field field) {
                    return unsafe.objectFieldOffset(field);
                }
            }

            final class Probe {
                static boolean probe() throws NoSuchMethodException {
                    return sun.misc.Unsafe.class.getDeclaredMethod("objectFieldOffset", Field.class) != null;
                }
            }

            final class HandleConstant {
                static ToLongBiFunction<sun.misc.Unsafe, Field> handle() {
                    return sun.misc.Unsafe::objectFieldOffset;
                }
            }

            final class Own {
                static long objectFieldOffset(Field field) {
                    return 0;
                }

                static long use(Field field) {
                    return objectFieldOffset(field);
                }
            }

            final class Named {
                Object held;

                static long direct(sun.misc.Unsafe unsafe) throws NoSuchFieldException {
                    return unsafe.objectFieldOffset(Named.class.getDeclaredField("held"));
                }

                static long stored(sun.misc.Unsafe unsafe) throws NoSuchFieldException {
                    Field field = Named.class.getDeclaredField("held");
                    return unsafe.objectFieldOffset(field);
                }

                static long joined(sun.misc.Unsafe unsafe, boolean flag) throws NoSuchFieldException {
                    return unsafe.objectFieldOffset(
                            flag ? Named.class.getDeclaredField("held") : Named.class.getDeclaredField("held"));
                }
            }

            public final class Driver { }
            """;

    private static final String UNNAMED_FIELD_CALL =
            UnsafeOffsetUses.UNNAMED + "call sun/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J";

    private static final String BY_NAME = "fixture/ByName#offset(Ljdk/internal/misc/Unsafe;)J";

    @TempDir
    static Path root;

    private static Path jar = Path.of("");

    @BeforeAll
    static void compile() throws IOException {
        jar = VarHandleGraphTest.compile(
                root.resolve("fixture"),
                "fixture",
                FIXTURE,
                "--add-exports",
                "java.base/jdk.internal.misc=ALL-UNNAMED");
    }

    @Test
    void everySiteButTheFieldFormsOfSunMiscIsFoundWithItsMethod() throws IOException {
        assertThat(byMethod(UnsafeOffsetUses.sites(jar, List.of())))
                .isEqualTo(Map.of(
                        BY_NAME,
                        List.of(
                                "call jdk/internal/misc/Unsafe#objectFieldOffset(Ljava/lang/Class;Ljava/lang/String;)J"),
                        "fixture/InternalField#offset(Ljdk/internal/misc/Unsafe;Ljava/lang/reflect/Field;)J",
                        List.of("call jdk/internal/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J"),
                        "fixture/Probe#probe()Z",
                        List.of("string objectFieldOffset"),
                        "fixture/HandleConstant#handle()Ljava/util/function/ToLongBiFunction;",
                        List.of("handle sun/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J")));
    }

    @Test
    void anUnlistedSiteIsRefusedWithItsJarMethodAndCode() throws IOException {
        final Map<UnsafeOffsetUses.Row, List<String>> sites = UnsafeOffsetUses.sites(jar, List.of());
        final UnsafeOffsetUses.Row byName = row(sites, BY_NAME);
        final Set<UnsafeOffsetUses.Row> others = new HashSet<>(sites.keySet());
        others.remove(byName);
        assertThat(UnsafeOffsetUses.refusals(sites, others))
                .containsExactly("an offset of Unsafe is not covered: unsafe-offset-uses.tsv has no row of " + BY_NAME
                        + " in client@fixture with the code " + byName.digest() + ": call jdk/internal/misc/Unsafe"
                        + "#objectFieldOffset(Ljava/lang/Class;Ljava/lang/String;)J");
    }

    @Test
    void listedSitesPass() throws IOException {
        final Map<UnsafeOffsetUses.Row, List<String>> sites = UnsafeOffsetUses.sites(jar, List.of());
        assertThat(UnsafeOffsetUses.refusals(sites, sites.keySet())).isEmpty();
    }

    @Test
    void aRowWithOtherCodeIsRefused() throws IOException {
        final Map<UnsafeOffsetUses.Row, List<String>> sites = UnsafeOffsetUses.sites(jar, List.of());
        final UnsafeOffsetUses.Row byName = row(sites, BY_NAME);
        final Set<UnsafeOffsetUses.Row> rows = new HashSet<>(sites.keySet());
        rows.remove(byName);
        rows.add(new UnsafeOffsetUses.Row(byName.library(), byName.method(), "0".repeat(64)));
        assertThat(UnsafeOffsetUses.refusals(sites, rows))
                .singleElement()
                .asString()
                .contains(BY_NAME + " in client@fixture with the code " + byName.digest());
    }

    @Test
    void aLibraryHasRowsOfItsJarApartFromTheClients() throws IOException {
        final Map<UnsafeOffsetUses.Row, List<String>> sites = UnsafeOffsetUses.sites(jar, List.of(jar));
        assertThat(sites.keySet().stream().map(UnsafeOffsetUses.Row::library).collect(Collectors.toList()))
                .containsExactly(
                        "client@fixture",
                        "client@fixture",
                        "client@fixture",
                        "client@fixture",
                        "fixture.jar",
                        "fixture.jar",
                        "fixture.jar",
                        "fixture.jar");
        final Set<UnsafeOffsetUses.Row> client =
                new HashSet<>(UnsafeOffsetUses.sites(jar, List.of()).keySet());
        assertThat(UnsafeOffsetUses.refusals(sites, client))
                .hasSize(4)
                .allMatch(text -> text.contains(" in fixture.jar "));
    }

    @Test
    void theListOfTheAnalysedJarsIsRead() throws IOException {
        // The test list adds the rows of the graph test fixtures (package fixture, analysed as the client).
        assertThat(UnsafeOffsetUses.rows())
                .filteredOn(row -> !row.method().startsWith("fixture/"))
                .isNotEmpty()
                .allMatch(row -> row.library().endsWith(".jar") && row.method().contains("#"));
    }

    @Test
    void theFieldsColumnNamesTheFieldsOfAMethodOnce() {
        assertThat(UnsafeOffsetUses.namedFields(
                        List.of(line("a.jar", "p/A#m()J", "\tp.B#f,p.C#g,p.B#f"), line("a.jar", "p/A#n()J", ""))))
                .contains(Map.entry("p/A#m()J", List.of("p.B#f", "p.C#g")));
    }

    /** Two releases of a library may declare other fields: only the rows of the program's own jars name any. */
    @Test
    void aRowOfAJarTheProgramLacksNamesNoFields() {
        final List<String> lines = List.of(
                line("a-1.jar", "p/A#m()J", "\tp.B#f"),
                line("a-2.jar", "p/A#m()J", "\tp.B#f,p.B#g"),
                line("client@fixture", "p/C#m()J", "\tp.D#h"));

        assertThat(UnsafeOffsetUses.namedFields(UnsafeOffsetUses.applying(lines, List.of(Path.of("lib", "a-1.jar")))))
                .containsOnly(Map.entry("p/A#m()J", List.of("p.B#f")), Map.entry("p/C#m()J", List.of("p.D#h")));
        assertThat(UnsafeOffsetUses.namedFields(UnsafeOffsetUses.applying(lines, List.of(Path.of("lib", "a-2.jar")))))
                .containsEntry("p/A#m()J", List.of("p.B#f", "p.B#g"));
    }

    /**
     * A row of a jar the program lacks is read by no check: it names no fields, takes no callers, derives nothing and
     * asks for no rows, so a new release's rows for its own library versions leave the runs of the others as they were.
     * The same rows of the client do all of that.
     */
    @Test
    void aRunReadsNoRowOfAJarTheProgramLacks() throws IOException {
        final List<String> read = new ArrayList<>();
        UnsafeOffsetUses.sites(jar, List.of())
                .keySet()
                .forEach(row -> read.add(String.join("\t", row.library(), row.method(), row.digest(), "read")));
        final String own = "fixture/Own#objectFieldOffset(Ljava/lang/reflect/Field;)J";
        final String fieldForm = "fixture/FieldForm#offset(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)J";
        final List<String> others = List.of(
                line("absent-1.jar", own, "\tfixture.Named#held,callers"),
                line("absent-1.jar", fieldForm, "\tfixture.Named#held,derived"),
                line("absent-1.jar", "fixture/Named#direct(Lsun/misc/Unsafe;)J", "\tpin"));
        final List<String> with = new ArrayList<>(read);
        with.addAll(others);

        for (final boolean universe : List.of(false, true)) {
            assertThat(UnsafeOffsetUses.refusals(jar, List.of(), universe, with))
                    .as("universe " + universe)
                    .isEqualTo(UnsafeOffsetUses.refusals(jar, List.of(), universe, read));
        }
        final List<String> client = new ArrayList<>(read);
        others.forEach(
                line -> client.add(line.replace("absent-1.jar", HandReadTables.client(HandReadTables.release()))));
        assertThat(UnsafeOffsetUses.refusals(jar, List.of(), false, client))
                .anySatisfy(text -> assertThat(text).contains("names fields of " + own))
                .anySatisfy(text -> assertThat(text).contains("names fields from the callers of a method"));
        assertThat(UnsafeOffsetUses.refusals(jar, List.of(), true, client))
                .anySatisfy(text -> assertThat(text).contains("derives fields from the bytecode"));
    }

    @Test
    void aMethodWhoseRowsNameDifferentFieldsNamesNone() {
        assertThat(UnsafeOffsetUses.namedFields(List.of(
                        line("a.jar", "p/A#m()J", "\tp.B#f"),
                        line("b.jar", "p/A#m()J", ""),
                        line("a.jar", "p/A#n()J", "\tp.B#f"),
                        line("b.jar", "p/A#n()J", "\tp.B#g"),
                        line("a.jar", "p/A#o()J", "\tp.B#f"),
                        line("b.jar", "p/A#o()J", "\tp.B#f"))))
                .contains(Map.entry("p/A#o()J", List.of("p.B#f")));
    }

    @Test
    void aFieldsColumnOfAnotherFormIsRefused() {
        for (final String column : List.of("\t", "\tp.B#f,", "\tp.B", "\tp.B#f#g", "\tp.B#f, p.C#g", "\tp.B#f\tx")) {
            assertThatThrownBy(() -> UnsafeOffsetUses.namedFields(List.of(line("a.jar", "p/A#m()J", column))))
                    .as(column)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not a row of");
        }
    }

    @Test
    void everyMethodOfAKeyWhoseRowNamesFieldsMustBeARowWithItsCode() {
        final UnsafeOffsetUses.Row read = new UnsafeOffsetUses.Row("a.jar", "p/A#m()J", "1".repeat(64));
        final UnsafeOffsetUses.Row copy = new UnsafeOffsetUses.Row("b.jar", "p/A#m()J", "2".repeat(64));
        final UnsafeOffsetUses.Row changed = new UnsafeOffsetUses.Row("a.jar", "p/A#n()J", "3".repeat(64));
        final UnsafeOffsetUses.Row other = new UnsafeOffsetUses.Row("a.jar", "p/A#o()J", "4".repeat(64));
        final String accepted = UnsafeOffsetUses.ACCEPTED + "call sun/misc/Unsafe#objectFieldOffset";
        final Map<UnsafeOffsetUses.Row, List<String>> every = new LinkedHashMap<>();
        every.put(read, List.of(accepted));
        every.put(copy, List.of(accepted));
        every.put(changed, List.of(accepted));
        every.put(other, List.of(accepted));
        final List<String> refusals = UnsafeOffsetUses.namingRefusals(
                every,
                Set.of(read, new UnsafeOffsetUses.Row("a.jar", "p/A#n()J", "5".repeat(64))),
                Set.of("p/A#m()J", "p/A#n()J"));
        assertThat(refusals).hasSize(2);
        assertThat(refusals.get(0)).contains("names fields of p/A#m()J", "in b.jar", "2".repeat(64));
        assertThat(refusals.get(1)).contains("names fields of p/A#n()J", "in a.jar", "3".repeat(64));
    }

    @Test
    void aRunRefusesAMethodOfTheAcceptedFormWhoseRowNamesFieldsForOtherCode() throws IOException {
        // The test list's row of fixture/Driver#pinnedHelper()J (UnsafeOffsetUniverseGraphTest) names fields; this
        // method of that key has other code.
        final Path other = VarHandleGraphTest.compile(root.resolve("other-code"), "fixture", """
                package fixture;

                public final class Driver {
                    static sun.misc.Unsafe unsafe;

                    static long pinnedHelper() throws Exception {
                        return unsafe.objectFieldOffset(Driver.class.getDeclaredField("unsafe"));
                    }
                }
                """);
        assertThat(UnsafeOffsetUses.refusals(other, List.of(), false))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("names fields of fixture/Driver#pinnedHelper()J"));
    }

    @Test
    void theScanHoldsTheAcceptedFormTooAndARowNamingFieldsRefusesAnUnreadCopy() throws IOException {
        final Map<String, List<String>> every = byMethod(UnsafeOffsetUses.scan(jar, List.of()));
        assertThat(every.get("fixture/FieldForm#offset(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)J"))
                .filteredOn(use -> !use.startsWith(UnsafeOffsetUses.UNNAMED))
                .isNotEmpty()
                .allMatch(use -> use.startsWith(UnsafeOffsetUses.ACCEPTED));
        assertThat(every.get("fixture/StaticForms#base(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)Ljava/lang/Object;"))
                .filteredOn(use -> !use.startsWith(UnsafeOffsetUses.UNNAMED))
                .hasSize(2)
                .allMatch(use -> use.startsWith(UnsafeOffsetUses.ACCEPTED));
        final Map<UnsafeOffsetUses.Row, List<String>> both = UnsafeOffsetUses.scan(jar, List.of(jar));
        final String key = "fixture/FieldForm#offset(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)J";
        final UnsafeOffsetUses.Row client = both.keySet().stream()
                .filter(row -> row.method().equals(key)
                        && row.library().equals(HandReadTables.client(HandReadTables.release())))
                .findFirst()
                .orElseThrow();
        assertThat(UnsafeOffsetUses.namingRefusals(both, Set.of(client), Set.of(key)))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("names fields of " + key, "in fixture.jar"));
    }

    @Test
    void theMethodsWhoseRowsNameFieldsAreThoseWithTheColumn() {
        assertThat(UnsafeOffsetUses.namingMethods(
                        List.of(line("a.jar", "p/A#m()J", "\tp.B#f"), line("a.jar", "p/A#n()J", ""))))
                .containsExactly("p/A#m()J");
    }

    @Test
    void theFieldsColumnNamesFieldsByNameAndByClassTreeAndMarksMethodsWhoseCallersMustBeRows() {
        final List<String> lines = List.of(
                line("a.jar", "p/A#m()J", "\t*#x,p.B+#*,callers"),
                line("a.jar", "p/A#n()J", "\tcallers"),
                line("a.jar", "p/A#o()J", "\tp.B#f"));
        assertThat(UnsafeOffsetUses.namedFields(lines))
                .containsExactly(
                        Map.entry("p/A#m()J", List.of("*#x", "p.B+#*")), Map.entry("p/A#o()J", List.of("p.B#f")));
        assertThat(UnsafeOffsetUses.namingMethods(lines)).containsExactly("p/A#m()J", "p/A#n()J", "p/A#o()J");
        assertThat(UnsafeOffsetUses.callerMethods(lines)).containsExactly("p/A#m()J", "p/A#n()J");
    }

    @Test
    void aTokenOfAnotherFormIsRefused() {
        for (final String column : List.of("\tp.B+#f", "\t*#*", "\tp.B#*", "\t+#*", "\tcaller", "\tp.B+#*,")) {
            assertThatThrownBy(() -> UnsafeOffsetUses.namedFields(List.of(line("a.jar", "p/A#m()J", column))))
                    .as(column)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not a row of");
        }
    }

    @Test
    void everyMethodThatRefersToAMethodWhoseRowTakesItsCallersMustBeARowWithItsCode() {
        final String callee = "p/A#m(Ljava/lang/Object;)J";
        final UnsafeOffsetUses.Row read = new UnsafeOffsetUses.Row("a.jar", "p/B#c()J", "1".repeat(64));
        final UnsafeOffsetUses.Row unread = new UnsafeOffsetUses.Row("b.jar", "p/C#c()J", "2".repeat(64));
        final UnsafeOffsetUses.Row changed = new UnsafeOffsetUses.Row("a.jar", "p/D#c()J", "3".repeat(64));
        final UnsafeOffsetUses.Row unrelated = new UnsafeOffsetUses.Row("a.jar", "p/E#c()J", "4".repeat(64));
        final Map<UnsafeOffsetUses.Row, List<String>> every = new LinkedHashMap<>();
        every.put(read, List.of(UnsafeOffsetUses.INVOKES + callee));
        every.put(unread, List.of(UnsafeOffsetUses.INVOKES + callee));
        every.put(changed, List.of(UnsafeOffsetUses.INVOKES + callee));
        every.put(unrelated, List.of(UnsafeOffsetUses.INVOKES + "p/A#other()J"));
        final List<String> refusals = UnsafeOffsetUses.callerRefusals(
                every, Set.of(read, new UnsafeOffsetUses.Row("a.jar", "p/D#c()J", "5".repeat(64))), Set.of(callee));
        assertThat(refusals).hasSize(2);
        assertThat(refusals.get(0))
                .contains("from the callers of a method", "caller p/C#c()J in b.jar", "2".repeat(64));
        assertThat(refusals.get(1)).contains("caller p/D#c()J in a.jar", "3".repeat(64), callee);
    }

    @Test
    void theScanGivesWatchedMethodsWithoutSitesAndTheReferencesToCalleesByCallOrHandle() throws IOException {
        final String own = "fixture/Own#objectFieldOffset(Ljava/lang/reflect/Field;)J";
        final String unsafe = "sun/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J";
        final Map<UnsafeOffsetUses.Row, List<String>> scan =
                UnsafeOffsetUses.scan(jar, List.of(), Set.of("fixture/Driver#<init>()V"), Set.of(own, unsafe));
        final Map<String, List<String>> every = byMethod(scan);
        assertThat(every.get("fixture/Driver#<init>()V")).isEmpty();
        assertThat(every.get("fixture/Own#use(Ljava/lang/reflect/Field;)J"))
                .containsExactly(UnsafeOffsetUses.INVOKES + own);
        assertThat(every.get("fixture/HandleConstant#handle()Ljava/util/function/ToLongBiFunction;"))
                .contains(UnsafeOffsetUses.INVOKES + unsafe);
        assertThat(every.get("fixture/FieldForm#offset(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)J"))
                .contains(UnsafeOffsetUses.INVOKES + unsafe);
        assertThat(byMethod(UnsafeOffsetUses.unaccepted(scan)))
                .isEqualTo(byMethod(UnsafeOffsetUses.sites(jar, List.of())));
    }

    @Test
    void aRunRefusesACallerWithoutARowOfAMethodWhoseRowTakesItsCallers() throws IOException {
        // The test list's row of fixture/Driver#lwjglOffsetObject (UnsafeOffsetUniverseGraphTest) takes its callers.
        final Path other = VarHandleGraphTest.compile(root.resolve("unread-caller"), "fixture", """
                package fixture;

                final class Caller {
                    static long call() {
                        return Driver.lwjglOffsetObject(new Object(), new Object());
                    }
                }

                public final class Driver {
                    static long lwjglOffsetObject(Object container, Object value) {
                        return 0;
                    }
                }
                """);
        assertThat(UnsafeOffsetUses.refusals(other, List.of(), false))
                .anySatisfy(text -> assertThat(text)
                        .contains("from the callers of a method", "caller fixture/Caller#call()J in client"));
    }

    @Test
    void aCallByASubclassNameIsAReferenceAndAnOverridableMethodCannotTakeItsCallers() throws IOException {
        final Path owners = VarHandleGraphTest.compile(root.resolve("owners"), "fixture", """
                package fixture;

                class Base {
                    static long helper(Object value) {
                        return 0;
                    }

                    long open(Object value) {
                        return 0;
                    }
                }

                final class Sub extends Base {
                    static long call() {
                        return Sub.helper(null);
                    }
                }

                public final class Driver { }
                """);
        final String helper = "fixture/Base#helper(Ljava/lang/Object;)J";
        final String open = "fixture/Base#open(Ljava/lang/Object;)J";
        final Map<UnsafeOffsetUses.Row, List<String>> scan =
                UnsafeOffsetUses.scan(owners, List.of(), Set.of(), Set.of(helper, open));
        final Map<String, List<String>> every = byMethod(scan);
        assertThat(every.get("fixture/Sub#call()J")).containsExactly(UnsafeOffsetUses.INVOKES + helper);
        assertThat(every.get(open)).containsExactly(UnsafeOffsetUses.OVERRIDABLE);
        assertThat(every).doesNotContainKey(helper);
        assertThat(UnsafeOffsetUses.unaccepted(scan)).isEmpty();
        assertThat(UnsafeOffsetUses.callerRefusals(scan, scan.keySet(), Set.of(helper, open)))
                .singleElement()
                .satisfies(text -> assertThat(text).contains(open, "neither static nor private"));
    }

    @Test
    void anOffsetCallNamesItsFieldByConstantsOnlyWhenTheyAreLoadedRightBeforeIt() throws IOException {
        final Map<String, List<String>> every = byMethod(UnsafeOffsetUses.scan(jar, List.of()));
        assertThat(every.get("fixture/Named#direct(Lsun/misc/Unsafe;)J"))
                .containsExactly(UnsafeOffsetUses.ACCEPTED + "call sun/misc/Unsafe#objectFieldOffset"
                        + "(Ljava/lang/reflect/Field;)J");
        assertThat(every.get(BY_NAME)).noneMatch(use -> use.startsWith(UnsafeOffsetUses.UNNAMED));
        assertThat(every.get("fixture/Named#stored(Lsun/misc/Unsafe;)J")).contains(UNNAMED_FIELD_CALL);
        assertThat(every.get("fixture/Named#joined(Lsun/misc/Unsafe;Z)J")).contains(UNNAMED_FIELD_CALL);
        assertThat(every.get("fixture/FieldForm#offset(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)J"))
                .contains(UNNAMED_FIELD_CALL);
        assertThat(every.get("fixture/StaticForms#base(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)Ljava/lang/Object;"))
                .filteredOn(use -> use.startsWith(UnsafeOffsetUses.UNNAMED))
                .hasSize(2);
        assertThat(every.get("fixture/InternalField#offset(Ljdk/internal/misc/Unsafe;Ljava/lang/reflect/Field;)J"))
                .contains(UnsafeOffsetUses.UNNAMED
                        + "call jdk/internal/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J");
        assertThat(every.get("fixture/HandleConstant#handle()Ljava/util/function/ToLongBiFunction;"))
                .contains(UnsafeOffsetUses.UNNAMED
                        + "handle sun/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J");
    }

    @Test
    void anOffsetCallThatNamesItsFieldByNoConstantsNeedsARowThatNamesFields() {
        final UnsafeOffsetUses.Row named = new UnsafeOffsetUses.Row("a.jar", "p/A#m()J", "1".repeat(64));
        final UnsafeOffsetUses.Row unnamed = new UnsafeOffsetUses.Row("a.jar", "p/A#n()J", "2".repeat(64));
        final UnsafeOffsetUses.Row constants = new UnsafeOffsetUses.Row("a.jar", "p/A#o()J", "3".repeat(64));
        final String accepted = UnsafeOffsetUses.ACCEPTED + "call sun/misc/Unsafe#objectFieldOffset";
        final Map<UnsafeOffsetUses.Row, List<String>> every = new LinkedHashMap<>();
        every.put(named, List.of(accepted, UNNAMED_FIELD_CALL));
        every.put(unnamed, List.of(accepted, UNNAMED_FIELD_CALL));
        every.put(constants, List.of(accepted));
        assertThat(UnsafeOffsetUses.unnamedRefusals(every, Set.of("p/A#m()J")))
                .singleElement()
                .satisfies(text -> assertThat(text)
                        .contains("p/A#n()J in a.jar", "names its field by no constants", UNNAMED_FIELD_CALL));
    }

    @Test
    void anOffsetCallWithoutARowThatNothingTellsTheFieldOfMayMeanEveryField() throws IOException {
        final Path unnamed = VarHandleGraphTest.compile(root.resolve("unnamed"), "fixture", """
                package fixture;

                import java.lang.reflect.Field;

                final class Late {
                    static Field stored;

                    static long offset(sun.misc.Unsafe unsafe, Field field) {
                        return unsafe.objectFieldOffset(field);
                    }

                    static long any(sun.misc.Unsafe unsafe) {
                        return offset(unsafe, stored);
                    }
                }

                public final class Driver { }
                """);
        assertThat(UnsafeOffsetUses.refusals(unnamed, List.of(), true)).isEmpty();
        assertThat(UnsafeOffsetUses.refusals(unnamed, List.of(), false)).isEmpty();
        assertThat(UnsafeOffsetUses.namedFields(unnamed, List.of()))
                .contains(Map.entry(
                        "fixture/Late#offset(Lsun/misc/Unsafe;Ljava/lang/reflect/Field;)J",
                        List.of(UnsafeOffsetUses.EVERY_FIELD)));
    }

    @Test
    void aRunWithTheUniverseRefusesADerivedRowWhoseFieldsAreNotWhatTheBytecodeGives() throws IOException {
        // The test list's row of fixture/Driver#lwjglOffset (UnsafeOffsetUniverseGraphTest) is derived: fixture.Box+#*
        // from its callers; this method of that key names another field by constants.
        final Path other = VarHandleGraphTest.compile(root.resolve("other-derived"), "fixture", """
                package fixture;

                import java.util.function.LongPredicate;

                final class Other {
                    Object o;
                }

                public final class Driver {
                    static sun.misc.Unsafe unsafe;

                    static long lwjglOffset(Class<?> containerType, Class<?> fieldType, LongPredicate predicate)
                            throws Exception {
                        java.lang.reflect.Field field = Other.class.getDeclaredField("o");
                        return unsafe.objectFieldOffset(field);
                    }
                }
                """);
        final String derived = "derives fields from the bytecode, but the fields of fixture/Driver#lwjglOffset";
        assertThat(UnsafeOffsetUses.refusals(other, List.of(), true))
                .anySatisfy(text -> assertThat(text).contains(derived, "[fixture.Box+#*] there", "[fixture.Other#o]"));
        assertThat(UnsafeOffsetUses.refusals(other, List.of(), false)).noneMatch(text -> text.contains(derived));
    }

    /**
     * The main list names other fields for JOML's {@code checkVector2i} in its two versions ({@code BYTES} came with the
     * later one): the check of a program takes those of the jar it has. Other code in a jar with rows is refused; a jar
     * without rows is settled by the run itself.
     */
    @Test
    void aRunTakesTheFieldsOfTheRowsOfItsOwnJarsOnly() throws IOException {
        final Path compiled = VarHandleGraphTest.compile(root.resolve("two-versions"), "joml", """
                package org.joml;

                import java.lang.reflect.Field;

                class MemUtil {
                    static class MemUtilUnsafe {
                        static sun.misc.Unsafe unsafe;
                        static Field field;

                        static long checkVector2i() {
                            return unsafe.objectFieldOffset(field);
                        }
                    }
                }

                public final class Driver { }
                """);
        final Path client = VarHandleGraphTest.compile(root.resolve("two-versions-client"), "fixture", """
                package fixture;

                public final class Driver { }
                """);
        final String unnamed = "names its field by no constants";
        final Path listed = Files.copy(compiled, root.resolve("joml-1.10.8.jar"));
        final Path unlisted = Files.copy(compiled, root.resolve("joml-0.jar"));

        assertThat(UnsafeOffsetUses.refusals(client, List.of(listed), true))
                .anySatisfy(text -> assertThat(text).contains("checkVector2i", "has no row of it in joml-1.10.8.jar"))
                .noneMatch(text -> text.contains(unnamed));
        assertThat(UnsafeOffsetUses.refusals(client, List.of(unlisted), true)).isEmpty();
        assertThat(UnsafeOffsetUses.namedFields(client, List.of(unlisted)))
                .contains(Map.entry(
                        "org/joml/MemUtil$MemUtilUnsafe#checkVector2i()J", List.of(UnsafeOffsetUses.EVERY_FIELD)));
    }

    private static String line(final String library, final String method, final String fields) {
        return library + "\t" + method + "\t" + "0".repeat(64) + "\twhat the code does" + fields;
    }

    private static Map<String, List<String>> byMethod(final Map<UnsafeOffsetUses.Row, List<String>> sites) {
        final Map<String, List<String>> byMethod = new TreeMap<>();
        sites.forEach((row, uses) -> byMethod.put(row.method(), uses));
        return byMethod;
    }

    private static UnsafeOffsetUses.Row row(final Map<UnsafeOffsetUses.Row, List<String>> sites, final String method) {
        return sites.keySet().stream()
                .filter(row -> row.method().equals(method))
                .findFirst()
                .orElseThrow();
    }
}
