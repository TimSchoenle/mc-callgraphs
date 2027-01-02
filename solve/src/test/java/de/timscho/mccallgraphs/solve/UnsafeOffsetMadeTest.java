package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * {@link UnsafeOffsetUses#made}: a method with an offset site that has no row gets its fields from the bytecode. Each
 * form stands for one a library of the game has; where the bytecode does not tell the field, every field counts or the
 * run is refused.
 */
class UnsafeOffsetMadeTest {

    private static final String SOURCE = """
            package fixture;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            class Base { int address; }

            class Holder extends Base { float x; float y; static int count; }

            record Pair(int left) {}

            public final class Driver {
                static Unsafe unsafe;
                static Field stored;
                static Object kept;

                long ofAnybody(Class<?> type) throws Exception {
                    return unsafe.objectFieldOffset(above(type));
                }

                static long afterAnybody() throws Exception {
                    return unsafe.objectFieldOffset(above(Holder.class));
                }

                static Field above(Class<?> type) throws NoSuchFieldException {
                    return type.getSuperclass().getDeclaredField("address");
                }

                static long names(String end) throws Exception {
                    long sum = 0;
                    for (String name : new String[] {"x", "y"}) {
                        sum += unsafe.objectFieldOffset(Holder.class.getDeclaredField(name + end));
                    }
                    return sum;
                }

                static long helper() throws Exception {
                    return unsafe.objectFieldOffset(find(Holder.class, "address"));
                }

                static long otherHelper() throws Exception {
                    return unsafe.objectFieldOffset(find(Holder.class, "x"));
                }

                static Field find(Class<?> root, String name) throws NoSuchFieldException {
                    Class<?> type = root;
                    do {
                        try {
                            return type.getDeclaredField(name);
                        } catch (NoSuchFieldException e) {
                            type = type.getSuperclass();
                        }
                    } while (type != null);
                    throw new NoSuchFieldException(name);
                }

                static long ofStatic(ClassLoader loader, boolean old) throws Exception {
                    Field field = Class.forName("fixture.Holder", false, loader)
                            .getDeclaredField(old ? "total" : "count");
                    return unsafe.staticFieldOffset(field) + unsafe.staticFieldBase(field).hashCode();
                }

                static long shared(Field field) {
                    return unsafe.objectFieldOffset(field);
                }

                static long called() throws Exception {
                    return shared(Holder.class.getDeclaredField("y"));
                }

                static long nobodyCallsThis(Field field) {
                    return shared(field);
                }

                static long nobodyCalls(Field field) {
                    return unsafe.objectFieldOffset(field);
                }

                static long oneOfTwo() throws Exception {
                    Field there = Holder.class.getDeclaredField("x");
                    Field gone = Holder.class.getDeclaredField("gone");
                    return unsafe.objectFieldOffset(there) + unsafe.objectFieldOffset(gone);
                }

                static long unknown() {
                    return unsafe.objectFieldOffset(stored);
                }

                static void asks() throws Exception {
                    Class<?> type = unsafe.getClass();
                    type.getDeclaredMethod("objectFieldOffset", Field.class);
                }

                static void asksAndHides() throws Exception {
                    String.class.getDeclaredMethod("objectFieldOffset", Field.class);
                    hide();
                }

                static void hide() {}

                static void keeps() throws Exception {
                    Class<?> type = unsafe.getClass();
                    Method method = type.getDeclaredMethod("objectFieldOffset", Field.class);
                    kept = method;
                }

                static long ofRecord() throws Exception {
                    Field field = Pair.class.getDeclaredField("left");
                    return unsafe.objectFieldOffset(field);
                }

                static long ofClass() throws Exception {
                    Field field = Holder.class.getDeclaredField("x");
                    return unsafe.objectFieldOffset(field);
                }

                static long ofNothing() throws Exception {
                    Field field = Holder.class.getDeclaredField("gone");
                    return unsafe.objectFieldOffset(field);
                }

                static long unknownInternal() {
                    return unsafe.objectFieldOffset(stored);
                }
            }
            """;

    private static final String DRIVER = "fixture/Driver#";

    @TempDir
    static Path root;

    private static UnsafeOffsetUses.Made made =
            new UnsafeOffsetUses.Made(Set.of(), Map.of(), Set.of(), Set.of(), List.of());

    @BeforeAll
    static void compile() throws IOException {
        System.setProperty(CallGraphRun.RELEASE, "fixture");
        final Path jar = VarHandleGraphTest.compile(root.resolve("made"), "fixture", SOURCE);
        made = UnsafeOffsetUses.made(internal(jar), List.of(), List.of());
    }

    @BeforeEach
    void release() {
        System.setProperty(CallGraphRun.RELEASE, "fixture");
    }

    /**
     * The same jar, but the last four methods use the Unsafe inside Java, which no source here may name, and the call of
     * {@code hide} is an invokedynamic that gets the name of an offset method.
     */
    private static Path internal(final Path jar) throws IOException {
        final Path target = root.resolve("internal.jar");
        try (ZipFile in = new ZipFile(jar.toFile());
                ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            for (final ZipEntry entry : in.stream().toList()) {
                out.putNextEntry(new ZipEntry(entry.getName()));
                final byte[] bytes = in.getInputStream(entry).readAllBytes();
                out.write(entry.getName().endsWith("Driver.class") ? moved(bytes) : bytes);
            }
        }
        return target;
    }

    private static byte[] moved(final byte[] bytes) {
        final ClassWriter writer = new ClassWriter(0);
        new ClassReader(bytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9, writer) {
                            @Override
                            public MethodVisitor visitMethod(
                                    final int access,
                                    final String name,
                                    final String descriptor,
                                    final String signature,
                                    final String[] exceptions) {
                                final MethodVisitor to =
                                        super.visitMethod(access, name, descriptor, signature, exceptions);
                                return List.of("ofRecord", "ofClass", "ofNothing", "unknownInternal", "asksAndHides")
                                                .contains(name)
                                        ? new Internal(to)
                                        : to;
                            }
                        },
                        0);
        return writer.toByteArray();
    }

    /** Names the other Unsafe in each call and field. */
    private static final class Internal extends MethodVisitor {

        private Internal(final MethodVisitor to) {
            super(Opcodes.ASM9, to);
        }

        @Override
        public void visitMethodInsn(
                final int opcode,
                final String owner,
                final String name,
                final String descriptor,
                final boolean isInterface) {
            if (name.equals("hide")) {
                final Handle bootstrap = new Handle(Opcodes.H_INVOKESTATIC, owner, "link", "()V", false);
                super.visitInvokeDynamicInsn(name, descriptor, bootstrap, "objectFieldOffset");
                return;
            }
            super.visitMethodInsn(
                    opcode, owner.replace("sun/misc/", "jdk/internal/misc/"), name, descriptor, isInterface);
        }

        @Override
        public void visitFieldInsn(final int opcode, final String owner, final String name, final String descriptor) {
            super.visitFieldInsn(opcode, owner, name, descriptor.replace("sun/misc/", "jdk/internal/misc/"));
        }
    }

    private static List<String> fieldsOf(final String method) {
        return made.fields().entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(DRIVER + method + "("))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseThrow(() -> new AssertionError("nothing made of " + method + ": " + made));
    }

    /** As in JOML: the name is put together at run time, the class is known. */
    @Test
    void aNameThatIsNoConstantMayBeThatOfEveryFieldOfTheClass() {
        assertThat(fieldsOf("names"))
                .containsExactlyInAnyOrder("fixture.Holder#x", "fixture.Holder#y", "fixture.Holder#count");
    }

    /** As in JOML: the helper searches the superclasses, too. Each call of it is read with its own arguments. */
    @Test
    void aHelperIsReadWithTheArgumentsOfTheOneCall() {
        assertThat(fieldsOf("helper")).containsExactly("fixture.Base#address");
        assertThat(fieldsOf("otherHelper")).containsExactly("fixture.Holder#x");
    }

    /** As in Netty: the name depends on the version of Java, and only one of them is declared. */
    @Test
    void anOffsetOfAStaticFieldIsFollowedToo() {
        assertThat(fieldsOf("ofStatic")).containsExactly("fixture.Holder#count");
    }

    @Test
    void whereTheBytecodeDoesNotTellEveryFieldCounts() {
        assertThat(fieldsOf("unknown")).containsExactly(UnsafeOffsetUses.EVERY_FIELD);
        assertThat(made.wide())
                .containsExactlyInAnyOrder(
                        DRIVER + "unknown()J",
                        DRIVER + "nobodyCalls(Ljava/lang/reflect/Field;)J",
                        DRIVER + "oneOfTwo()J",
                        DRIVER + "ofAnybody(Ljava/lang/Class;)J");
    }

    /** Only reflection could call it, and with any field. */
    @Test
    void forAMethodNoCodeCallsEveryFieldCounts() {
        assertThat(fieldsOf("nobodyCalls")).containsExactly(UnsafeOffsetUses.EVERY_FIELD);
    }

    /** As in Netty: an old helper that nothing uses any more adds nothing to the fields the other callers pass. */
    @Test
    void aCallerNoCodeCallsAddsNoField() {
        assertThat(fieldsOf("shared")).containsExactly("fixture.Holder#y");
    }

    /** A call without a field is not hidden by another call of the method that has one. */
    @Test
    void eachCallNeedsAField() {
        assertThat(fieldsOf("oneOfTwo")).containsExactly(UnsafeOffsetUses.EVERY_FIELD);
        assertThat(made.stops()).anySatisfy(stop -> assertThat(stop).contains("ofNothing()J", "names no field"));
    }

    /** The one derivation of a run goes on after a method whose fields it cannot tell. */
    @Test
    void aMethodThatStopsLeavesNothingBehindForTheNext() {
        assertThat(fieldsOf("ofAnybody")).containsExactly(UnsafeOffsetUses.EVERY_FIELD);
        assertThat(fieldsOf("afterAnybody")).containsExactly("fixture.Base#address");
    }

    @Test
    void aNameInTheArgumentsOfAnInvokedynamicRefusesTheRun() {
        assertThat(made.stops())
                .anySatisfy(stop -> assertThat(stop).contains("asksAndHides()V", "where no lookup can be read"));
    }

    /** As in Netty: the code asks whether the method exists. Code that keeps the method could call it. */
    @Test
    void aQuestionWhetherAMethodExistsObtainsNoOffset() {
        assertThat(fieldsOf("asks")).isEmpty();
        assertThat(made.stops())
                .anySatisfy(stop -> assertThat(stop).contains(DRIVER + "keeps()V", "used for more than the question"));
    }

    /** The Unsafe inside Java also gives offsets of fields of records, which the analysis leaves out. */
    @Test
    void theUnsafeInsideJavaNeverGetsEveryFieldAndNoRecord() {
        assertThat(fieldsOf("ofClass")).containsExactly("fixture.Holder#x");
        assertThat(made.stops())
                .hasSize(5)
                .anySatisfy(stop -> assertThat(stop).contains("ofRecord()J", "a field of a record"))
                .anySatisfy(stop -> assertThat(stop).contains("unknownInternal()J", "a Field from opcode"));
    }
}
