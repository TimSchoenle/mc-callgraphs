package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link StackWalkModel} with the JDK analysed, against what a virtual machine runs on the same class: the function
 * handed to {@link StackWalker#walk}, the predicates on its frames, and calls on the object it returns and on what the
 * frames give.
 */
@SlowTest
class StackWalkGraphTest {

    private static final String SOURCE = """
            package fixture;
            import java.util.function.Predicate;
            public final class Main {
                static final class Server { }
                Server server() { return null; }
                static final java.util.Set<String> RAN = new java.util.TreeSet<>();
                static final class Found {
                    final StackTraceElement element;
                    Found(StackTraceElement element) { this.element = element; }
                    void used() { RAN.add("used"); named(this.element.getMethodName()); }
                }
                static final class Failure extends RuntimeException {
                    void caught() { RAN.add("caught"); }
                }
                static void named(String name) { if (name.length() > 0) { onName(name.concat("x")); } }
                static void onName(String name) { RAN.add("onName"); }
                static Found function(java.util.stream.Stream<StackWalker.StackFrame> frames) {
                    RAN.add("function");
                    return new Found(frames.filter(Main::frame).findFirst().get().toStackTraceElement());
                }
                static boolean frame(StackWalker.StackFrame frame) {
                    RAN.add("frame");
                    new Tester().test(frame.getDeclaringClass());
                    new Named().test(frame.getMethodName());
                    return true;
                }
                static final class Tester implements Predicate<Class<?>> {
                    @Override public boolean test(Class<?> type) { RAN.add("Tester"); type.getName(); return true; }
                }
                static final class Named implements Predicate<String> {
                    @Override public boolean test(String name) { RAN.add("Named"); return name.isEmpty(); }
                }
                static Object failing(java.util.stream.Stream<StackWalker.StackFrame> frames) { throw new Failure(); }
                static void each(StackWalker.StackFrame frame) { RAN.add("each"); }
                static Object dropped(java.util.stream.Stream<StackWalker.StackFrame> frames) {
                    frames.forEach(Main::droppedFrame);
                    return null;
                }
                static void droppedFrame(StackWalker.StackFrame frame) {
                    RAN.add("dropped");
                    frame.getClassName();
                }
                static final class Callee {
                    static void call(StackWalker walker) { caller(walker.getCallerClass()); }
                    static void caller(Class<?> type) { RAN.add("caller"); type.getSimpleName(); }
                }
                public static void main(String[] args) {
                    StackWalker walker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
                    walker.walk(Main::function).used();
                    walker.forEach(Main::each);
                    Callee.call(walker);
                    StackWalker.getInstance(
                            java.util.Set.of(StackWalker.Option.DROP_METHOD_INFO,
                                    StackWalker.Option.RETAIN_CLASS_REFERENCE))
                            .walk(Main::dropped);
                    try {
                        walker.walk(Main::failing);
                    } catch (Failure failure) {
                        failure.caught();
                    }
                }
            }
            """;

    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    Path root;

    @Test
    void reachesWhatAVirtualMachineRuns() throws IOException, ReflectiveOperationException {
        final Path classes = Files.createDirectories(this.root.resolve("classes"));
        final Path source = Files.writeString(this.root.resolve("Main.java"), SOURCE, StandardCharsets.UTF_8);
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(null, null, null, "-g", "-d", classes.toString(), source.toString()))
                .isZero();
        try (URLClassLoader loader =
                new URLClassLoader(new java.net.URL[] {classes.toUri().toURL()}, null)) {
            final Class<?> main = loader.loadClass("fixture.Main");
            main.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            final var ran = main.getDeclaredField("RAN");
            ran.setAccessible(true);
            assertThat(ran.get(null))
                    .as("what the virtual machine ran")
                    .hasToString("[Named, Tester, caller, caught, dropped, each, frame, function, onName, used]");
        }

        final Path jar = this.jar(classes);
        for (final String options : List.of(
                "cs:ci;" + StackWalkGraphTest.options(),
                "cs:1-scopeHybrid;" + StackWalkGraphTest.options(),
                ObjectMethodsGraphTest.moduleOptions())) {
            assertReached(this.analyse(jar, options));
            assertThat(this.callees("fixture/Main$Callee#caller(Ljava/lang/Class;)V"))
                    .as("the class of the caller")
                    .contains("java/lang/Class#getSimpleName()Ljava/lang/String;");
            assertThat(this.callees("fixture/Main#droppedFrame(Ljava/lang/StackWalker$StackFrame;)V"))
                    .as("a frame without method information")
                    .contains("java/lang/ClassFrameInfo#getClassName()Ljava/lang/String;");
        }
    }

    private static void assertReached(final Set<String> names) {
        assertThat(names)
                .contains(
                        "fixture/Main#function(Ljava/util/stream/Stream;)Lfixture/Main$Found;",
                        "fixture/Main#frame(Ljava/lang/StackWalker$StackFrame;)Z",
                        "fixture/Main$Tester#test(Ljava/lang/Class;)Z",
                        "fixture/Main$Named#test(Ljava/lang/String;)Z",
                        "fixture/Main$Found#used()V",
                        "fixture/Main#each(Ljava/lang/StackWalker$StackFrame;)V",
                        "fixture/Main#droppedFrame(Ljava/lang/StackWalker$StackFrame;)V",
                        "fixture/Main#onName(Ljava/lang/String;)V",
                        "fixture/Main$Failure#caught()V",
                        "java/lang/Class#getName()Ljava/lang/String;",
                        "java/lang/StackTraceElement#getMethodName()Ljava/lang/String;",
                        "java/lang/String#concat(Ljava/lang/String;)Ljava/lang/String;");
    }

    private Set<String> callees(final String method) throws IOException {
        return SolvedCalls.read(this.root.resolve("graph"), KEY).callees(method);
    }

    private static String options() throws IOException {
        return "implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                + ObjectMethodsGraphTest.modulePlugins();
    }

    private Path jar(final Path classes) throws IOException {
        final Path jar = this.root.resolve("fixture.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out);
                Stream<Path> files = Files.walk(classes)) {
            for (final Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }

    private Set<String> analyse(final Path jar, final String options) throws IOException {
        final Path out = this.root.resolve("graph");
        FinalProfile.analyse(
                out,
                this.root.resolve("work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of("fixture/"),
                options,
                "fixture/Main#server()Lfixture/Main$Server;",
                KEY);
        return SolvedCalls.read(out, KEY).reached();
    }
}
