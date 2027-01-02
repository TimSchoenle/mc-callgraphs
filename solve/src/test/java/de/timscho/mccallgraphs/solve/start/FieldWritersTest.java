package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every way to write a private field of an annotation object must be found. */
class FieldWritersTest {

    private static final Path OFFSET_USES =
            Path.of("src/main/resources/de/timscho/mccallgraphs/solve/unsafe-offset-uses.tsv");
    private static final int FIELDS = 4;
    private static final String HANDLER = "sun.reflect.annotation.AnnotationInvocationHandler";

    /** The fields the rule reads, and the types an object of the handler has beside its own. */
    private static final Set<String> OWN = Set.of("type", "memberMethods");

    private static final Set<String> TYPES =
            Set.of(HANDLER, "java.lang.Object", "java.lang.reflect.InvocationHandler", "java.io.Serializable");

    @TempDir
    private Path folder;

    private Path jar(final Map<String, byte[]> files) throws IOException {
        final Path jar = this.folder.resolve("some.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (final Map.Entry<String, byte[]> file : files.entrySet()) {
                out.putNextEntry(new ZipEntry(file.getKey()));
                out.write(file.getValue());
                out.closeEntry();
            }
        }
        return jar;
    }

    private static byte[] type(final String name, final Consumer<CodeBuilder> code) {
        return ClassFile.of()
                .build(
                        ClassDesc.of("a." + name),
                        type -> type.withMethodBody("run", ConstantDescs.MTD_void, ClassFile.ACC_STATIC, code));
    }

    private static byte[] text(final String name, final String text) {
        return type(name, code -> code.ldc(text).pop().return_());
    }

    private static byte[] manifest(final String line) {
        return ("Manifest-Version: 1.0\n" + line + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** Whether what a row of the table says about its fields can mean a field the rule reads. */
    private static boolean covers(final String token) {
        final String[] parts = token.split("#", 2);
        if (parts.length < 2) {
            return false;
        }
        if (parts[1].equals("*")) {
            return TYPES.contains(parts[0].replace("+", ""));
        }
        return OWN.contains(parts[1]) && (parts[0].equals("*") || parts[0].equals(HANDLER));
    }

    @Test
    void everyClassThatIsAWayIsFound() throws IOException {
        final byte[] agent = type(
                "ByAgent",
                code -> code.aconst_null()
                        .aconst_null()
                        .invokeinterface(
                                ClassDesc.of("java.lang.instrument.Instrumentation"),
                                "getObjectSize",
                                MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_Object))
                        .pop2()
                        .return_());
        final byte[] opening = type(
                "ByOpening",
                code -> code.aconst_null()
                        .ldc("some.place")
                        .aconst_null()
                        .invokevirtual(
                                ClassDesc.of("java.lang.Module"),
                                "implAddOpens",
                                MethodTypeDesc.of(
                                        ConstantDescs.CD_void,
                                        ConstantDescs.CD_String,
                                        ClassDesc.of("java.lang.Module")))
                        .return_());
        final Path jar = this.jar(Map.of(
                "a/ByText.class", text("ByText", HANDLER),
                "a/ByAgent.class", agent,
                "a/ByOpening.class", opening,
                "a/Harmless.class", text("Harmless", "annotation"),
                "META-INF/MANIFEST.MF", manifest("Main-Class: a.ByText")));

        assertEquals(List.of("a/ByAgent", "a/ByOpening", "a/ByText"), FieldWriters.inJars(List.of(jar)));
    }

    @Test
    void aManifestThatOpensJavaIsFound() throws IOException {
        for (final String line : List.of("Add-Opens: java.base/java.lang", "Launcher-Agent-Class: a.B")) {
            final Path jar = this.jar(Map.of("META-INF/MANIFEST.MF", manifest(line)));
            assertEquals(List.of("some.jar!/META-INF/MANIFEST.MF"), FieldWriters.inJars(List.of(jar)), line);
        }
    }

    @Test
    void anArgumentThatOpensAModuleIsFound() throws IOException {
        final Path file = this.folder.resolve("version.json");
        Files.writeString(file, "[\"--add-exports\", \"java.base/jdk.internal.misc=ALL-UNNAMED\"]");
        assertEquals(List.of(), FieldWriters.inArguments(file));
        Files.writeString(file, "[\"--add-opens\", \"java.base/java.lang=ALL-UNNAMED\"]");
        assertEquals(List.of("--add-opens"), FieldWriters.of(List.of(), file));
    }

    /** Offsets are the way the start does not search. Each use of one is in this table, or names its class. */
    @Test
    void noRowOfTheOffsetTableCoversTheFields() throws IOException {
        try (Stream<String> lines = Files.lines(OFFSET_USES)) {
            final List<String> tokens = lines.filter(line -> !line.startsWith("#"))
                    .map(line -> line.split("\t", -1))
                    .filter(columns -> columns.length > FIELDS)
                    .flatMap(columns -> Stream.of(columns[FIELDS].split(",")))
                    .toList();

            assertFalse(tokens.isEmpty());
            assertEquals(
                    List.of(), tokens.stream().filter(FieldWritersTest::covers).toList());
        }
    }

    @Test
    void aRowThatCoversThemWouldBeSeen() {
        assertEquals(
                List.of("*#type", HANDLER + "#memberMethods", "java.lang.Object+#*"),
                Stream.of("*#type", HANDLER + "#memberMethods", "java.lang.Object+#*", "*#selectedKeys", "derived")
                        .filter(FieldWritersTest::covers)
                        .toList());
    }
}
