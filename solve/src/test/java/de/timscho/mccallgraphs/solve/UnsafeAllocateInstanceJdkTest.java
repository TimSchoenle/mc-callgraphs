package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what the fork's model of {@code Unsafe#allocateInstance} leaves out: on the JDK the analysis runs on (this JVM's,
 * {@code CallGraphRun} refuses another release), both {@code sun.misc.Unsafe} and {@code jdk.internal.misc.Unsafe}
 * throw for an array class and for {@code java.lang.Class}, so no object of such a class comes from the call. What
 * matters for the model is that no object is made, not the exception's type, which the test prints per case (measured
 * on Temurin 25.0.5: {@code InstantiationException} for an array class, {@code IllegalAccessException} for
 * {@code java.lang.Class}). A concrete class is allocated, which shows the probe reaches the method.
 */
class UnsafeAllocateInstanceJdkTest {

    private static final String PROBE = """
            package fixture;
            import java.lang.reflect.Field;
            public final class Main {
                static final class Concrete { }
                interface Allocator { Object allocate(Class<?> type) throws Exception; }
                public static void main(String[] args) throws Exception {
                    System.out.println("jdk " + System.getProperty("java.vendor") + " "
                            + System.getProperty("java.runtime.version") + " " + System.getProperty("java.home"));
                    Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                    field.setAccessible(true);
                    sun.misc.Unsafe misc = (sun.misc.Unsafe) field.get(null);
                    jdk.internal.misc.Unsafe internal = jdk.internal.misc.Unsafe.getUnsafe();
                    probe("sun.misc", misc::allocateInstance);
                    probe("jdk.internal.misc", internal::allocateInstance);
                }
                static void probe(String api, Allocator allocator) {
                    for (Class<?> type : new Class<?>[] {int[].class, Object[].class, Class.class, Concrete.class}) {
                        String outcome;
                        try {
                            outcome = "object " + allocator.allocate(type).getClass().getName();
                        } catch (Exception e) {
                            outcome = "thrown " + e.getClass().getName();
                        }
                        System.out.println(api + " " + type.getName() + " " + outcome);
                    }
                }
            }
            """;

    private static final String EXPORT = "java.base/jdk.internal.misc=ALL-UNNAMED";

    @Test
    void anArrayClassAndClassAreNotAllocated(@TempDir final Path root) throws IOException, InterruptedException {
        final Path source = root.resolve("src/fixture/Main.java");
        Files.createDirectories(Objects.requireNonNull(source.getParent()));
        Files.writeString(source, PROBE, StandardCharsets.UTF_8);
        final Path classes = root.resolve("classes");
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(null, null, null, "--add-exports", EXPORT, "-d", classes.toString(), source.toString()))
                .isZero();
        final Path output = root.resolve("output.txt");
        final Process process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        UtcZone.ARGUMENT,
                        "-Xmx64m",
                        "--add-exports",
                        EXPORT,
                        "-cp",
                        classes.toString(),
                        "fixture.Main")
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        process.getOutputStream().close();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the probe ended").isTrue();
        final List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
        System.out.println(String.join(System.lineSeparator(), lines));

        assertThat(process.exitValue()).as("the probe's exit").isZero();
        assertThat(lines.getFirst())
                .as("the probe's JDK is this JVM's")
                .endsWith(" " + System.getProperty("java.home"));
        final List<String> cases = lines.subList(1, lines.size());
        assertThat(cases).hasSize(8);
        for (final String api : List.of("sun.misc ", "jdk.internal.misc ")) {
            for (final String refused : List.of("[I", "[Ljava.lang.Object;", "java.lang.Class")) {
                assertThat(cases)
                        .as("%s%s throws and gives no object", api, refused)
                        .anyMatch(line -> line.startsWith(api + refused + " thrown java."));
            }
            assertThat(cases).contains(api + "fixture.Main$Concrete object fixture.Main$Concrete");
        }
    }
}
