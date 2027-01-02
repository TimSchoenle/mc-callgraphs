package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Objects passed through the JDK's own {@code VarHandle} users: Tai-e with the module's own plugin list on a fixture
 * compiled in the test, the JDK analysed, so that the queue and the atomics store and read their contents through the
 * handles of their own class initializers.
 */
@SlowTest
class VarHandleQueueGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.util.concurrent.ConcurrentLinkedQueue;
            import java.util.concurrent.atomic.AtomicReference;
            import java.util.concurrent.atomic.AtomicReferenceArray;

            interface Task { void run(); }

            final class Queued implements Task { public void run() { } }
            final class Referenced implements Task { public void run() { } }
            final class Indexed implements Task { public void run() { } }

            public final class Driver {
                public static void main(String[] args) {
                    run();
                    server();
                }

                static void run() {
                    ConcurrentLinkedQueue<Task> queue = new ConcurrentLinkedQueue<>();
                    queue.offer(new Queued());
                    queue.poll().run();
                    AtomicReference<Task> reference = new AtomicReference<>();
                    reference.getAndSet(new Referenced());
                    reference.get().run();
                    AtomicReferenceArray<Task> array = new AtomicReferenceArray<>(1);
                    array.set(0, new Indexed());
                    array.get(0).run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String RUN = "fixture/Driver#run()V";

    @TempDir
    Path root;

    @Test
    void objectsPassedThroughTheQueueAndTheAtomicsReachTheirReaders() throws IOException {
        final Path out = this.root.resolve("graph");
        CallGraphRun.analyse(
                out,
                this.root.resolve("work"),
                VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        final Set<String> callees = new HashSet<>();
        ObjectMethodsGraphTest.sites(out).getOrDefault(RUN, Map.of()).values().forEach(callees::addAll);
        assertThat(callees).contains("fixture/Queued#run()V", "fixture/Referenced#run()V", "fixture/Indexed#run()V");
    }
}
