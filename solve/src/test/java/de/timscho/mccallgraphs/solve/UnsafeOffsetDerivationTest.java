package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link UnsafeOffsetDerivation} and {@link UnsafeOffsetUses#derivedRefusals} on compiled fixtures: the fields of a row
 * marked {@value UnsafeOffsetUses#DERIVED} are derived again from the bytecode, and a list whose fields, callers, helpers
 * or rows differ from the derivation, or a derivation that stops, is refused.
 */
class UnsafeOffsetDerivationTest {

    /** LWJGL's shape of an offset site, as in {@code UnsafeOffsetUniverseGraphTest} (METHOD {@code lwjgl}). */
    private static final String LWJGL = """
            package fixture;

            import java.lang.reflect.Field;
            import java.lang.reflect.Modifier;
            import java.util.function.LongPredicate;
            import sun.misc.Unsafe;

            class Box { Object ref; int mark; }

            final class SubBox extends Box { Object extra; }

            final class Any implements LongPredicate { public boolean test(long value) { return true; } }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) throws Exception {
                    Box box = new Box();
                    offset = lwjglOffsetObject(box, new Object());
                    lwjglOffsetInt(box);
                    if (args.length > 1) {
                        lwjglFields(Class.forName(args[1]));
                    }
                }

                static long lwjglOffsetInt(Object container) {
                    return lwjglOffset(container.getClass(), int.class, new Any());
                }

                static long lwjglOffsetObject(Object container, Object value) {
                    return lwjglOffset(container.getClass(), value.getClass(), new Any());
                }

                static long lwjglOffset(Class<?> containerType, Class<?> fieldType, LongPredicate predicate) {
                    Class<?> type = containerType;
                    while (type != Object.class) {
                        for (Field field : lwjglFields(type)) {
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

                static Field[] lwjglFields(Class<?> type) {
                    return type.getDeclaredFields();
                }
            }
            """;

    /** Offset calls the derivation stops at, or whose method has another offset site. */
    private static final String OTHERS = """
            package fixture;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            final class Holder {
                static Field field;
                Object h;
            }

            public final class Driver {
                static Unsafe unsafe;

                static long stored() {
                    return unsafe.objectFieldOffset(Holder.field);
                }

                static long withStatic(Field other) throws Exception {
                    Field held = Holder.class.getDeclaredField("h");
                    return unsafe.objectFieldOffset(held)
                            + unsafe.getClass().getMethod("staticFieldOffset", Field.class).hashCode();
                }

                static long missing() throws Exception {
                    Field none = String.class.getDeclaredField("none");
                    return unsafe.objectFieldOffset(none);
                }
            }
            """;

    private static final String ROOT =
            "fixture/Driver#lwjglOffset(Ljava/lang/Class;Ljava/lang/Class;Ljava/util/function/LongPredicate;)J";
    private static final String INT = "fixture/Driver#lwjglOffsetInt(Ljava/lang/Object;)J";
    private static final String OBJECT = "fixture/Driver#lwjglOffsetObject(Ljava/lang/Object;Ljava/lang/Object;)J";
    private static final String FIELDS = "fixture/Driver#lwjglFields(Ljava/lang/Class;)[Ljava/lang/reflect/Field;";
    private static final String MAIN = "fixture/Driver#main([Ljava/lang/String;)V";
    private static final String STORED = "fixture/Driver#stored()J";
    private static final String WITH_STATIC = "fixture/Driver#withStatic(Ljava/lang/reflect/Field;)J";
    private static final String MISSING = "fixture/Driver#missing()J";
    private static final String DERIVES = "derives fields from the bytecode, but ";

    @TempDir
    static Path root;

    private static Path lwjgl = Path.of("");

    private static Path others = Path.of("");

    @BeforeAll
    static void compile() throws IOException {
        lwjgl = VarHandleGraphTest.compile(root.resolve("lwjgl"), "fixture", LWJGL);
        others = VarHandleGraphTest.compile(root.resolve("others"), "fixture", OTHERS);
    }

    @Test
    void theDerivationGivesTheFieldsOfARootAndTheMethodsTheyRestOn() throws IOException {
        final UnsafeOffsetDerivation.Derivation derivation =
                new UnsafeOffsetDerivation(lwjgl, List.of()).derive(Set.of(ROOT));
        assertThat(derivation.fields()).containsExactly(Map.entry(ROOT, Set.of("fixture.Box+#*")));
        assertThat(derivation.callers()).containsExactlyInAnyOrder(ROOT, INT, OBJECT);
        assertThat(derivation.watched()).containsExactly(FIELDS);
        assertThat(derivation.pinned()).containsExactlyInAnyOrder(INT, OBJECT, MAIN, FIELDS);
    }

    @Test
    void rowsThatAreWhatTheBytecodeGivesPass() throws IOException {
        assertThat(refusals(lwjgl, rows())).isEmpty();
    }

    @Test
    void aRowWhoseFieldsDifferFromTheBytecodeIsRefused() throws IOException {
        final List<String> more = rows();
        more.set(0, line(ROOT, "\tfixture.Box+#*,fixture.SubBox#extra,callers,derived"));
        assertThat(refusals(lwjgl, more))
                .singleElement()
                .satisfies(text -> assertThat(text)
                        .contains(
                                DERIVES,
                                "the fields of " + ROOT,
                                "[fixture.Box+#*, fixture.SubBox#extra] there",
                                "[fixture.Box+#*] in the bytecode"));
        final List<String> none = rows();
        none.set(0, line(ROOT, "\tcallers,derived"));
        assertThat(refusals(lwjgl, none))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("the fields of " + ROOT + " are [] there"));
    }

    @Test
    void aMethodWhoseCallersTheFieldsComeFromNeedsTheWord() throws IOException {
        final List<String> lines = rows();
        lines.set(1, line(INT, ""));
        assertThat(refusals(lwjgl, lines))
                .singleElement()
                .satisfies(text -> assertThat(text).contains(DERIVES + "has no row of " + INT + " with callers"));
    }

    @Test
    void theWordCallersWhereTheBytecodeTakesNoFieldsFromTheCallersIsRefused() throws IOException {
        final List<String> lines = rows();
        lines.set(4, line(MAIN, "\tcallers"));
        assertThat(refusals(lwjgl, lines))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("takes no fields from the callers of " + MAIN));
    }

    @Test
    void aHelperTheFieldsRelyOnNeedsARowWithTheLastColumn() throws IOException {
        final List<String> lines = rows();
        lines.set(3, line(FIELDS, ""));
        assertThat(refusals(lwjgl, lines))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("has no row of " + FIELDS + " with the last column"));
    }

    @Test
    void theWordPinWhereTheFieldsRelyOnNoCodeIsRefused() throws IOException {
        final List<String> lines = rows();
        lines.set(4, line(MAIN, "\tpin"));
        assertThat(refusals(lwjgl, lines))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("rely on no code of " + MAIN));
    }

    @Test
    void aMethodTheFieldsRelyOnNeedsARow() throws IOException {
        final List<String> lines = rows();
        lines.remove(4);
        assertThat(refusals(lwjgl, lines))
                .singleElement()
                .satisfies(text -> assertThat(text).contains("has no row of " + MAIN + ", whose code"));
    }

    @Test
    void rowsOfMethodsThatAreNotInTheJarsAreNotDerived() throws IOException {
        assertThat(refusals(others, rows())).isEmpty();
    }

    @Test
    void aFieldTheDerivationCannotFollowStopsItAndRefusesTheRun() throws IOException {
        assertThatThrownBy(() -> new UnsafeOffsetDerivation(others, List.of()).derive(Set.of(STORED)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("a Field from opcode " + org.objectweb.asm.Opcodes.GETSTATIC);
        assertThat(refusals(others, List.of(line(STORED, "\tfixture.Holder#h,derived"))))
                .singleElement()
                .satisfies(text -> assertThat(text).contains(DERIVES + "the derivation of [" + STORED + "] stops"));
    }

    @Test
    void aJdkClassThatDoesNotDeclareTheNameStopsTheDerivation() throws IOException {
        assertThatThrownBy(() -> new UnsafeOffsetDerivation(others, List.of()).derive(Set.of(MISSING)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("[java/lang/String] declares no [none] in the analysed JDK");
    }

    @Test
    void aRootWithAnOffsetSiteTheDerivationDoesNotTraceIsRefused() throws IOException {
        assertThat(refusals(others, List.of(line(WITH_STATIC, "\tfixture.Holder#h,derived"))))
                .singleElement()
                .satisfies(text -> assertThat(text)
                        .contains(
                                WITH_STATIC + " in client@fixture has an offset site the derivation does not trace",
                                "staticFieldOffset"));
    }

    @Test
    void aRootWithoutAFieldOffsetCallStopsTheDerivation() throws IOException {
        assertThatThrownBy(() -> new UnsafeOffsetDerivation(lwjgl, List.of()).derive(Set.of(MAIN)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no offset call in " + MAIN);
    }

    @Test
    void aClassInTwoJarsStopsTheDerivation() throws IOException {
        assertThatThrownBy(() -> new UnsafeOffsetDerivation(lwjgl, List.of(lwjgl)).derive(Set.of(ROOT)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("a second copy of fixture/Driver");
    }

    @Test
    void theWordDerivedNamesNoField() {
        assertThat(UnsafeOffsetUses.namedFields(List.of(line(ROOT, "\tfixture.Box+#*,callers,derived"))))
                .containsExactly(Map.entry(ROOT, List.of("fixture.Box+#*")));
    }

    /** The rows Gen gave for the LWJGL fixture: the root, its two callers, the helper, and main, which calls both. */
    private static List<String> rows() {
        return new ArrayList<>(List.of(
                line(ROOT, "\tfixture.Box+#*,callers,derived"),
                line(INT, "\tcallers"),
                line(OBJECT, "\tcallers"),
                line(FIELDS, "\tpin"),
                line(MAIN, "")));
    }

    private static List<String> refusals(final Path jar, final List<String> lines) throws IOException {
        final Map<UnsafeOffsetUses.Row, List<String>> every = UnsafeOffsetUses.scan(
                jar, List.of(), UnsafeOffsetUses.namingMethods(lines), UnsafeOffsetUses.callerMethods(lines));
        return UnsafeOffsetUses.derivedRefusals(jar, List.of(), lines, every);
    }

    private static String line(final String method, final String fields) {
        return HandReadTables.client(HandReadTables.release()) + "\t" + method + "\t" + "0".repeat(64)
                + "\twhat the code does" + fields;
    }
}
