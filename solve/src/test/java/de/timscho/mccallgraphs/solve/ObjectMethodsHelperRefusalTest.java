package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A record method site whose primitive component needs a static helper the analysed JDK lacks: the fixture's jar
 * carries its own {@code java.lang.runtime.ObjectMethods} with the bootstrap and without any {@code eq}, which the
 * analysis reads in place of the JDK's.
 */
@SlowTest
class ObjectMethodsHelperRefusalTest {

    private static final String FIXTURE = """
            package fixture;

            interface Shape { }

            final class Dot implements Shape { }

            record Pair(Shape s, int a) { }

            public final class Driver {
                public static void main(String[] args) {
                    Shape dot = new Dot();
                    keep("n" + new Pair(dot, 1).equals(new Pair(dot, 2)) + new Pair(dot, 3).hashCode());
                }

                static void keep(String text) { }

                static final class Server { }

                static Server server() { return null; }
            }
            """;

    @TempDir
    Path root;

    @Test
    void aSiteWhosePrimitiveHelperIsMissingStaysUnresolvedWithItsReason() throws IOException {
        final Path classes = this.root.resolve("classes");
        final Path sources = Files.createDirectories(this.root.resolve("src/fixture"));
        final Path driver = Files.writeString(sources.resolve("Driver.java"), FIXTURE, StandardCharsets.UTF_8);
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), driver.toString()))
                .isZero();
        Files.createDirectories(classes.resolve("java/lang/runtime"));
        Files.write(classes.resolve("java/lang/runtime/ObjectMethods.class"), bootstrapOnly());
        final Path out = this.root.resolve("graph");
        CallGraphRun.analyse(
                out,
                this.root.resolve("work"),
                ObjectMethodsGraphTest.jar(classes, this.root.resolve("fixture.jar")),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                ObjectMethodsGraphTest.SERVER_GETTER,
                List.of("client fixture", "format 1"));
        final List<String> unresolved = Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8);
        final int equalsBci = indyBci(classes, "equals");
        assertThat(unresolved.stream().filter(row -> row.contains(ObjectMethodsGraphTest.BOOTSTRAP)))
                .containsExactly("fixture/Pair#equals(Ljava/lang/Object;)Z\t" + equalsBci + "\tindy\t"
                        + ObjectMethodsGraphTest.BOOTSTRAP + ":primitive-helper");
        final Map<String, Map<Integer, Set<String>>> graph = ObjectMethodsGraphTest.sites(out);
        assertThat(graph)
                .as("the refused site keeps no call, not even the reference component's built before the refusal")
                .doesNotContainKey("fixture/Pair#equals(Ljava/lang/Object;)Z");
        assertThat(graph.get("fixture/Pair#hashCode()I"))
                .as("the hashCode site needs the box's helper, which the JDK has")
                .containsExactly(Map.entry(
                        indyBci(classes, "hashCode"),
                        Set.of("java/lang/Object#hashCode()I", "java/lang/Integer#hashCode(I)I")));
    }

    private static int indyBci(final Path classes, final String method) throws IOException {
        final List<Integer> found = ObjectMethodsGraphTest.indyBcis(classes, "Pair", method);
        assertThat(found).as("Pair#" + method + " invokedynamic instructions").hasSize(1);
        return found.get(0);
    }

    /** {@code java.lang.runtime.ObjectMethods} with only the bootstrap, which returns null. */
    private static byte[] bootstrapOnly() {
        return ClassFile.of()
                .build(
                        ClassDesc.of("java.lang.runtime.ObjectMethods"),
                        owner -> owner.withSuperclass(ConstantDescs.CD_Object)
                                .withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL)
                                .withMethodBody(
                                        "bootstrap",
                                        ObjectMethodsGraphTest.bootstrapType(),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> code.aconst_null().areturn()));
    }
}
