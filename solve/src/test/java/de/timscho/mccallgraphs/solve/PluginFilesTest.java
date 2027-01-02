package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class PluginFilesTest {

    @TempDir
    Path root;

    /**
     * The form of a fixture class: what javac writes for debuggers (the source file, a line, a local's and a parameter's
     * name) and what runs (the constant, the descriptor, an annotation, the order of the fields and the methods).
     */
    record Form(
            String source,
            int line,
            String local,
            String parameter,
            int constant,
            String descriptor,
            boolean annotated,
            boolean reversed) {

        static Form base() {
            return new Form("A.java", 10, "x", "p", 7, "(I)I", false, false);
        }
    }

    /**
     * A class {@code p/A} with the fields {@code f} and {@code g} and the methods {@code a} and {@code b}, each
     * returning the constant plus its argument.
     */
    static byte[] classFile(final Form form) {
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "p/A", null, "java/lang/Object", null);
        writer.visitSource(form.source(), null);
        if (form.annotated()) {
            writer.visitAnnotation("Lp/Marker;", false).visitEnd();
        }
        for (final String name : form.reversed() ? List.of("g", "f") : List.of("f", "g")) {
            writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, "I", null, null)
                    .visitEnd();
        }
        for (final String name : form.reversed() ? List.of("b", "a") : List.of("a", "b")) {
            final MethodVisitor method =
                    writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, form.descriptor(), null, null);
            method.visitParameter(form.parameter(), 0);
            method.visitCode();
            final Label start = new Label();
            final Label end = new Label();
            method.visitLabel(start);
            method.visitLineNumber(form.line(), start);
            method.visitLdcInsn(form.constant());
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(Opcodes.IADD);
            method.visitVarInsn(Opcodes.ISTORE, 1);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitInsn(Opcodes.IRETURN);
            method.visitLabel(end);
            method.visitLocalVariable(form.local(), "I", null, start, end, 1);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] canonical(final Form form) throws IOException {
        return PluginFiles.canonical("p/A.class", classFile(form));
    }

    @Test
    void whatOnlyDebuggersReadLeavesTheCanonicalFormEqual() throws IOException {
        final byte[] base = canonical(Form.base());

        assertThat(classFile(new Form("B.java", 20, "y", "q", 7, "(I)I", false, false)))
                .as("the fixture's class files differ")
                .isNotEqualTo(classFile(Form.base()));
        assertThat(canonical(new Form("B.java", 20, "y", "q", 7, "(I)I", false, false)))
                .as("another source file name, line, local name and parameter name")
                .isEqualTo(base);
        assertThat(canonical(new Form("A.java", 10, "x", "p", 7, "(I)I", false, true)))
                .as("the fields and the methods in the other order")
                .isEqualTo(base);
    }

    @Test
    void whatRunsChangesTheCanonicalForm() throws IOException {
        final byte[] base = canonical(Form.base());

        assertThat(canonical(new Form("A.java", 10, "x", "p", 8, "(I)I", false, false)))
                .as("a constant")
                .isNotEqualTo(base);
        assertThat(canonical(new Form("A.java", 10, "x", "p", 7, "(J)I", false, false)))
                .as("a signature")
                .isNotEqualTo(base);
        assertThat(canonical(new Form("A.java", 10, "x", "p", 7, "(I)I", true, false)))
                .as("an annotation")
                .isNotEqualTo(base);
    }

    @Test
    void javacOutputOfAnEditThatChangesNoCodeHasTheSameCanonicalForm() throws IOException {
        final String base = """
                package p;

                public class A {
                    public static int a(int p) {
                        int x = p + 7;
                        return x;
                    }
                }
                """;
        final String edited = """
                package p;

                /** Javadoc. */
                public class A {

                    // a comment
                    public static int a(int q) {
                        int renamed
                            = q + 7;
                        return renamed;
                    }
                }
                """;
        final String changed = base.replace("p + 7", "p + 8");

        final byte[] canonical = PluginFiles.canonical("p/A.class", this.compile("base", base));
        assertThat(this.compile("edited", edited))
                .as("javac -g -parameters writes other class files")
                .isNotEqualTo(this.compile("again", base));
        assertThat(PluginFiles.canonical("p/A.class", this.compile("edited", edited)))
                .isEqualTo(canonical);
        assertThat(PluginFiles.canonical("p/A.class", this.compile("changed", changed)))
                .isNotEqualTo(canonical);
    }

    /** Compiles {@code p/A} with every debug attribute and the parameter names, as the build does. */
    private byte[] compile(final String name, final String source) throws IOException {
        final Path directory = this.root.resolve("javac").resolve(name);
        final Path file = directory.resolve("p/A.java");
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, source, StandardCharsets.UTF_8);
        final JavaCompiler javac = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK runs the tests");
        assertThat(javac.run(
                        null,
                        null,
                        null,
                        "-g",
                        "-parameters",
                        "-d",
                        directory.resolve("classes").toString(),
                        file.toString()))
                .isZero();
        return Files.readAllBytes(directory.resolve("classes/p/A.class"));
    }

    @Test
    void aJarAndADirectoryOfTheSameFilesHaveTheSameDigests() throws IOException {
        final Path directory = this.root.resolve("plugin");
        Files.createDirectories(directory.resolve("p"));
        Files.write(directory.resolve("p/A.class"), classFile(Form.base()));
        Files.writeString(directory.resolve("p/rows.tsv"), "row\n", StandardCharsets.UTF_8);
        final Path jar = this.root.resolve("plugin.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("p/"));
            out.closeEntry();
            put(out, "p/rows.tsv", "row\n".getBytes(StandardCharsets.UTF_8));
            put(out, "p/A.class", classFile(new Form("B.java", 20, "y", "q", 7, "(I)I", false, true)));
        }

        final Map<String, String> digests = PluginFiles.digests(directory);
        assertThat(digests).containsOnlyKeys("p/A.class", "p/rows.tsv");
        assertThat(PluginFiles.digests(jar)).isEqualTo(digests);
        assertThat(PluginFiles.read(jar, "p/rows.tsv")).isEqualTo("row\n".getBytes(StandardCharsets.UTF_8));
        assertThat(PluginFiles.read(jar, "p/none.tsv")).isNull();
        assertThat(PluginFiles.read(directory, "p/rows.tsv")).isEqualTo("row\n".getBytes(StandardCharsets.UTF_8));
        assertThat(PluginFiles.read(directory, "p/none.tsv")).isNull();
    }

    private static void put(final JarOutputStream out, final String name, final byte[] bytes) throws IOException {
        out.putNextEntry(new JarEntry(name));

        out.write(bytes);
        out.closeEntry();
    }

    @Test
    void aMalformedClassFileIsRefused() throws IOException {
        final Path directory = this.root.resolve("broken");
        Files.createDirectories(directory.resolve("p"));
        Files.writeString(directory.resolve("p/A.class"), "not a class", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> PluginFiles.digests(directory))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("p/A.class");
        assertThatThrownBy(() -> PluginFiles.digests(this.root.resolve("empty-dir-missing")))
                .isInstanceOf(IOException.class);
    }
}
