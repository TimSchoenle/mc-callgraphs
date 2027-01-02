package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphCacheTest {
    private static final String CONTENT = "# raw 3 starts 00\nrow\n# end 1\n";

    @TempDir
    private Path folder;

    private Path published;
    private Path root;
    private Path made;

    /** The start of a second and a third process for {@link #isMadeOnceByTwoProcesses}. */
    static void main(final String[] arguments) throws PackException {
        final Path folder = Path.of(arguments[0]);
        new GraphCache(folder.resolve("cache"))
                .graph(folder.resolve("published"), (packed, work) -> make(packed, folder.resolve("made"), 500));
    }

    @BeforeEach
    void publishASmallGraph() throws IOException {
        this.published = Files.createDirectory(this.folder.resolve("published"));
        this.root = this.folder.resolve("cache");
        this.made = Files.writeString(this.folder.resolve("made"), "");
        Files.writeString(this.published.resolve("contents.tsv"), "format\t1\n");
    }

    @Test
    void makesAGraphOnceAndAnotherOneBesideIt() throws IOException, PackException {
        final Path graph = this.graph();
        assertThat(this.graph()).isEqualTo(graph);
        assertThat(this.timesMade()).isEqualTo(1);
        assertThat(GraphCache.isWhole(graph)).isTrue();

        Files.writeString(this.published.resolve("contents.tsv"), "format\t1\nstarts.txt\t1\t" + "0".repeat(64) + "\n");
        assertThat(this.graph()).isNotEqualTo(graph);
        assertThat(this.timesMade()).isEqualTo(2);
    }

    @Test
    void makesABrokenGraphAnew() throws IOException, PackException {
        final Path file = this.graph().resolve("starts.txt.gz");
        final byte[] whole = Files.readAllBytes(file);

        Files.write(file, java.util.Arrays.copyOf(whole, whole.length - 1));
        this.graph();
        assertThat(file).hasBinaryContent(whole);

        Files.delete(file);
        this.graph();
        assertThat(file).hasBinaryContent(whole);

        final Path list = file.resolveSibling("facts.txt");
        final String rows = Files.readString(list);
        Files.writeString(list, rows.substring(0, rows.indexOf("# end")));
        this.graph();
        assertThat(list).hasContent(rows);
        assertThat(this.timesMade()).isEqualTo(4);
        this.requireNothingBeside(1);
    }

    @Test
    void findsAChangedByteOnlyWhenAskedToReadEverything() throws IOException, PackException {
        final Path graph = this.graph();
        final Path file = graph.resolve("starts.txt.gz");
        final byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length / 2] ^= 1;
        Files.write(file, bytes);

        assertThat(this.graph()).isEqualTo(graph);
        assertThat(this.timesMade()).isEqualTo(1);
        assertThat(GraphCache.isWhole(graph)).isFalse();
    }

    @Test
    void leavesNothingOfAMakerThatFails() throws IOException, PackException {
        final GraphCache cache = new GraphCache(this.root);
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> cache.graph(this.published, (packed, work) -> {
                    throw new PackException(PackException.Code.CONTENT_DIFFERS, "planted");
                }))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.CONTENT_DIFFERS));
        // the work of the failed one and a half graph of a stopped one are gone after the next
        final String key = "2-"
                + Checked.ofFile(this.published.resolve("contents.tsv"), "").sha256();
        Files.createDirectory(this.root.resolve(key + ".unfinished-1"));
        this.graph();
        this.requireNothingBeside(1);
    }

    @Test
    void isMadeOnceByTwoProcesses() throws IOException, InterruptedException {
        final List<Process> processes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            processes.add(new ProcessBuilder(
                            Path.of(System.getProperty("java.home"), "bin", "java")
                                    .toString(),
                            "-Duser.timezone=UTC",
                            "-Xmx64m",
                            "-cp",
                            System.getProperty("java.class.path"),
                            GraphCacheTest.class.getName(),
                            this.folder.toString())
                    .inheritIO()
                    .start());
        }
        for (final Process process : processes) {
            assertThat(process.waitFor()).isZero();
        }
        assertThat(this.timesMade()).isEqualTo(1);
    }

    /** Another class loader of the same process has the lock, but not our list of those who wait. */
    @Test
    void waitsForALockThatThisProcessHasElsewhere() throws Exception {
        final Path graph = this.graph();
        Files.delete(graph.resolve("starts.txt.gz"));
        final Path lock = this.root.resolve(graph.getFileName() + ".lock");
        final CompletableFuture<Path> waiting;
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            channel.lock();
            waiting = CompletableFuture.supplyAsync(this::graphOrFail);
            Thread.sleep(300);
            assertThat(waiting).isNotDone();
            assertThat(this.timesMade()).isEqualTo(1);
        }
        assertThat(waiting.get(20, TimeUnit.SECONDS)).isEqualTo(graph);
        assertThat(this.timesMade()).isEqualTo(2);
    }

    @Test
    void isMadeOnceByManyThreads() throws IOException {
        final List<Path> graphs = Stream.generate(() -> this.published)
                .limit(8)
                .parallel()
                .map(one -> this.graphOrFail())
                .toList();
        assertThat(graphs).hasSize(8).containsOnly(graphs.getFirst());
        assertThat(this.timesMade()).isEqualTo(1);
    }

    private Path graphOrFail() {
        try {
            return this.graph();
        } catch (final PackException e) {
            throw new AssertionError(e);
        }
    }

    private Path graph() throws PackException {
        return new GraphCache(this.root).graph(this.published, (packed, work) -> make(packed, this.made, 20));
    }

    private long timesMade() throws IOException {
        return Files.size(this.made);
    }

    private void requireNothingBeside(final int graphs) throws IOException {
        try (Stream<Path> all = Files.list(this.root)) {
            assertThat(all.filter(Files::isDirectory)).hasSize(graphs);
        }
    }

    private static void make(final Path packed, final Path made, final int millis) throws PackException {
        try (NewFolder target = NewFolder.of(packed)) {
            Files.writeString(made, "x", StandardOpenOption.APPEND);
            Thread.sleep(millis);
            final StoredFolder graph = new StoredFolder(target.path());
            try (OutputStream out = graph.create("starts.txt")) {
                out.write(CONTENT.getBytes(StandardCharsets.US_ASCII));
            }
            graph.writeList(List.of("starts.txt"), List.of());
            target.finish();
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "test", e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PackException(PackException.Code.IO, "test", e);
        }
    }
}
