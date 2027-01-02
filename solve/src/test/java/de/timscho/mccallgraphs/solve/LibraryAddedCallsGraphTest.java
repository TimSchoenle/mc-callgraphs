package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The calls the analysis adds to library code (the record methods {@link ObjectMethodsPlugin} generates for a library
 * record, the calls by which it models a string concatenation of a library method) are library calls like the IR's:
 * the client methods they reach are passages of the client site that calls into that library code. A client site
 * whose library callee reaches a client method only through such an added call has that method among its callees.
 */
@SlowTest
class LibraryAddedCallsGraphTest {

    /** Library methods that reach the object they get only through a call the analysis adds. */
    private static final String LIBRARY = """
            package lib;

            public final class Lib {
                record Box(Object value) { }

                private Lib() { }

                public static int hash(Object value) { return new Box(value).hashCode(); }

                public static String text(Object value) { return new Box(value).toString(); }

                public static boolean same(Object first, Object second) {
                    return new Box(first).equals(new Box(second));
                }
            }
            """;

    /**
     * One client method per library path, and per path a class whose override no client code calls: only the added
     * call of that library path can reach it. (Under {@code cs:ci} the JDK code a {@code toString} passes through is
     * shared, so a path may reach the other overrides as well; the test asks only for its own.)
     */
    private static final String CLIENT = """
            package fixture;

            import lib.Concat;
            import lib.Lib;

            public final class Main {
                static final class Hashed {
                    @Override public int hashCode() { hashed(); return 1; }
                }

                static final class Printed {
                    @Override public String toString() { printed(); return "p"; }
                }

                static final class Compared {
                    @Override public boolean equals(Object other) { compared(); return false; }

                    @Override public int hashCode() { return 2; }
                }

                static final class Joined {
                    @Override public String toString() { joined(); return "j"; }
                }

                static void hashed() { }

                static void printed() { }

                static void compared() { }

                static void joined() { }

                static int hashPath() { return Lib.hash(new Hashed()); }

                static String textPath() { return Lib.text(new Printed()); }

                static boolean samePath() { return Lib.same(new Compared(), new Compared()); }

                static String concatPath() { return Concat.text(new Joined()); }

                public static void main(String[] args) {
                    hashPath();
                    textPath();
                    samePath();
                    concatPath();
                }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphEntries.class.getName() + "," + ObjectMethodsPlugin.class.getName() + ","
            + CallGraphDump.class.getName() + "]";
    private static final List<String> KEY = List.of("client fixture", "format 1");

    private static final String HASH_PATH = "fixture/Main#hashPath()I";
    private static final String TEXT_PATH = "fixture/Main#textPath()Ljava/lang/String;";
    private static final String SAME_PATH = "fixture/Main#samePath()Z";
    private static final String CONCAT_PATH = "fixture/Main#concatPath()Ljava/lang/String;";
    private static final String HASHED = "fixture/Main$Hashed#hashCode()I";
    private static final String PRINTED = "fixture/Main$Printed#toString()Ljava/lang/String;";
    private static final String COMPARED = "fixture/Main$Compared#equals(Ljava/lang/Object;)Z";
    private static final String JOINED = "fixture/Main$Joined#toString()Ljava/lang/String;";

    @TempDir
    static Path root;

    private static @Nullable SolvedCalls view;

    @BeforeAll
    static void analyse() throws IOException {
        final Path libraryClasses = Files.createDirectories(root.resolve("library-classes"));
        final Path classes = Files.createDirectories(root.resolve("classes"));
        final Path lib = Files.writeString(
                Files.createDirectories(root.resolve("src/lib")).resolve("Lib.java"), LIBRARY, StandardCharsets.UTF_8);
        final Path main = Files.writeString(
                Files.createDirectories(root.resolve("src/fixture")).resolve("Main.java"),
                CLIENT,
                StandardCharsets.UTF_8);
        Files.write(Files.createDirectories(libraryClasses.resolve("lib")).resolve("Concat.class"), concatClass());
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", libraryClasses.toString(), lib.toString()))
                .isZero();
        assertThat(compiler.run(
                        null,
                        null,
                        null,
                        "-g",
                        "-cp",
                        libraryClasses.toString(),
                        "-d",
                        classes.toString(),
                        main.toString()))
                .isZero();
        final Path jar = ObjectMethodsGraphTest.jar(classes, root.resolve("fixture.jar"));
        final Path library = ObjectMethodsGraphTest.jar(libraryClasses, root.resolve("library.jar"));
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                jar,
                List.of(library),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS,
                KEY);
        view = SolvedCalls.read(out, KEY);
    }

    @Test
    void aLibraryRecordsGeneratedHashCodeReachesTheClientComponentsHashCode() {
        assertThat(callees(HASH_PATH))
                .as("the generated hashCode of the library record calls the component's hashCode")
                .contains(HASHED);
    }

    @Test
    void aLibraryRecordsGeneratedToStringReachesTheClientComponentsToString() {
        assertThat(callees(TEXT_PATH))
                .as("the generated toString of the library record calls the component's toString")
                .contains(PRINTED);
    }

    @Test
    void aLibraryRecordsGeneratedEqualsReachesTheClientComponentsEquals() {
        assertThat(callees(SAME_PATH))
                .as("the generated equals of the library record compares the components by their equals")
                .contains(COMPARED);
    }

    @Test
    void aLibraryStringConcatenationReachesTheClientArgumentsToString() {
        assertThat(callees(CONCAT_PATH))
                .as("the model of the library's concatenation turns its object argument into a string")
                .contains(JOINED);
    }

    private static Set<String> callees(final String caller) {
        return Objects.requireNonNull(view, "the analysed graph").callees(caller);
    }

    /**
     * A library class javac cannot write: {@code static String text(Object)}, whose string concatenation passes its
     * object argument to the invokedynamic instruction itself. javac turns an object operand into a string by an
     * IR call of {@code String#valueOf} first, so only older compilers' library code leaves the conversion to the
     * concatenation, which the analysis then models by an added call.
     */
    private static byte[] concatClass() {
        final MethodTypeDesc type = MethodTypeDesc.of(ConstantDescs.CD_String, ConstantDescs.CD_Object);
        final DirectMethodHandleDesc bootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.of("java.lang.invoke.StringConcatFactory"),
                "makeConcatWithConstants",
                MethodTypeDesc.of(
                        ConstantDescs.CD_CallSite,
                        ConstantDescs.CD_MethodHandles_Lookup,
                        ConstantDescs.CD_String,
                        ConstantDescs.CD_MethodType,
                        ConstantDescs.CD_String,
                        ConstantDescs.CD_Object.arrayType()));
        return ClassFile.of()
                .build(
                        ClassDesc.of("lib.Concat"),
                        owner -> owner.withSuperclass(ConstantDescs.CD_Object)
                                .withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL)
                                .withMethodBody(
                                        "text",
                                        type,
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> code.aload(0)
                                                .invokedynamic(DynamicCallSiteDesc.of(
                                                        bootstrap, "makeConcatWithConstants", type, "c\u0001"))
                                                .areturn()));
    }
}
