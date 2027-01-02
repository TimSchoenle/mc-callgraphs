package de.timscho.mccallgraphs.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import de.timscho.mccallgraphs.fetch.Fetcher;
import de.timscho.mccallgraphs.fetch.LocalFetcher;
import de.timscho.mccallgraphs.packer.FrontEnd;
import de.timscho.mccallgraphs.packer.PackException;
import de.timscho.mccallgraphs.packer.PinnedFiles;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A small release on a server of this machine. The step that makes the graph is replaced, as it needs a solver. */
class GraphStoreTest {

    private static final GraphName GRAPH = new GraphName("client", "26.3", 1);
    private static final String RELEASE = "/releases/" + GRAPH + "/";

    @TempDir
    private Path folder;

    private final Map<String, byte[]> served = new TreeMap<>();
    private final List<String> asked = new ArrayList<>();
    private final AtomicInteger made = new AtomicInteger();
    private HttpServer server;
    private String rootName = "store";
    private int stores;

    @BeforeEach
    void start() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.server.createContext("/", exchange -> {
            final String path = exchange.getRequestURI().getPath();
            this.asked.add(path);
            final byte[] content = this.served.get(path);
            exchange.sendResponseHeaders(content == null ? 404 : 200, content == null ? -1 : content.length);
            if (content != null) {
                exchange.getResponseBody().write(content);
            }
            exchange.close();
        });
        this.server.start();
        this.serve(RELEASE + "contents.tsv", "format\t1\n");
        this.serve(RELEASE + "calls.bin.xz", "numbers");
        this.serve(RELEASE + "solver.jar", "solver");
        this.serve("/game/client.jar", "game");
        this.serve("/game/library.jar", "library");
        this.serve("/game/release", "version");
        this.serve("/game/modules", "modules");
    }

    @AfterEach
    void stop() {
        this.server.stop(0);
    }

    @Test
    void fetchesOnceAndNeedsNoNetworkAfterThat() throws IOException, InterruptedException {
        final LockFile.Pin pin = this.release();

        final Path graph = this.store().open(pin);

        assertThat(graph.resolve("calls.txt")).hasContent("numbers, game, library, version, modules, solver");
        assertThat(this.asked).hasSize(8).doesNotHaveDuplicates();
        this.server.stop(0);
        assertThat(this.store().open(pin)).isEqualTo(graph);
        assertThat(this.offline().open(pin)).isEqualTo(graph);
        assertThat(this.made).hasValue(1);
    }

    @Test
    void refusesEveryFileThatIsNotTheOneOfTheList() throws IOException {
        final LockFile.Pin pin = this.release();
        for (final String path : List.copyOf(this.served.keySet())) {
            final byte[] right = Objects.requireNonNull(this.served.get(path));
            final byte[] wrong = right.clone();
            wrong[wrong.length / 2] ^= 1;
            this.served.put(path, wrong);
            this.rootName = "store" + this.stores++; // what was fetched rightly before is not asked for again

            assertThatThrownBy(() -> this.store().open(pin))
                    .as(path)
                    .isInstanceOf(StoreException.class)
                    .hasMessageContaining(GRAPH.toString())
                    .hasMessageContaining("has the checksum");

            this.served.put(path, right);
        }
        assertThat(this.made).hasValue(0);
    }

    @Test
    void saysWhichFileTheServerDoesNotHave() throws IOException {
        final LockFile.Pin pin = this.release();
        this.served.remove("/game/library.jar");

        assertThatThrownBy(() -> this.store().open(pin))
                .isInstanceOf(StoreException.class)
                .hasMessageContaining("library.jar")
                .hasMessageContaining("404");
    }

    @Test
    void stopsWithoutANetworkAndTakesNoOtherGraph() throws IOException, InterruptedException {
        final LockFile.Pin pin = this.release();
        this.store().open(pin);
        this.serve(RELEASE + "contents.tsv", "format\t1\nstarts.txt\t1\t" + "0".repeat(64) + "\n");
        final LockFile.Pin other = this.release();
        this.server.stop(0);

        assertThatThrownBy(() -> this.store().open(other))
                .isInstanceOf(StoreException.class)
                .hasMessageContaining("cannot be had");
        assertThatThrownBy(() -> this.offline().open(other))
                .isInstanceOf(StoreException.class)
                .hasMessageContaining("offline");
        assertThat(this.made).hasValue(1);
    }

    @Test
    void anOfflineBuildTakesNoDamagedFile() throws IOException, InterruptedException {
        final LockFile.Pin pin = this.release();
        this.store().open(pin);
        final Path list = this.root().resolve("releases").resolve(pin.sha256()).resolve("files.tsv");
        final byte[] bytes = Files.readAllBytes(list);
        bytes[bytes.length - 3] ^= 1;
        Files.write(list, bytes);

        assertThatThrownBy(() -> this.offline().open(pin))
                .isInstanceOf(StoreException.class)
                .hasMessageContaining("damaged");
    }

    /** The front end runs the code in it. */
    @Test
    void theReaderBesideTheRuntimeIsAlwaysThatOfTheRunningJava() throws IOException, InterruptedException {
        final LockFile.Pin pin = this.release();
        final Path graph = this.store().open(pin);
        final Path reader;
        try (var all = Files.walk(this.root().resolve("runtimes"))) {
            reader = all.filter(one -> one.endsWith("jrt-fs.jar")).findFirst().orElseThrow();
        }
        Files.writeString(reader, "planted");
        Files.delete(graph.resolve("calls.txt"));

        this.store().open(pin);

        assertThat(this.made).hasValue(2);
        assertThat(reader).hasSameBinaryContentAs(Path.of(System.getProperty("java.home"), "lib", "jrt-fs.jar"));
    }

    @Test
    void aGraphThatCouldNotBeMadeSaysWhy() throws IOException {
        final LockFile.Pin pin = this.release();
        final Fetcher fetcher = LocalFetcher.to(Set.of());
        final GraphStore store = new GraphStore(
                this.root(),
                this.address("/releases/"),
                fetcher::fetch,
                fetcher::fetch,
                (published, files, frontEnd, packed, work) -> {
                    throw new PackException(PackException.Code.CONTENT_DIFFERS, "calls.bin");
                });

        assertThatThrownBy(() -> store.open(pin))
                .isInstanceOf(StoreException.class)
                .hasMessageContaining("CONTENT_DIFFERS: calls.bin");
    }

    @Test
    void aBrokenGraphIsDeletedAndMadeAgain() throws IOException, InterruptedException {
        final LockFile.Pin pin = this.release();
        final Path graph = this.store().open(pin);
        assertThat(this.store().deleteIfBroken(graph)).isFalse();

        Files.writeString(graph.resolve("calls.txt"), "Numbers, game, library, version, modules, solver");

        assertThat(this.store().deleteIfBroken(graph)).isTrue();
        assertThat(this.store().open(pin).resolve("calls.txt")).content().startsWith("numbers");
    }

    private Path root() {
        return this.folder.resolve(this.rootName);
    }

    private GraphStore store() {
        final Fetcher fetcher = LocalFetcher.to(Set.of());
        return new GraphStore(this.root(), this.address("/releases/"), fetcher::fetch, fetcher::fetch, this::make);
    }

    /** As a build without a network opens it. */
    private GraphStore offline() {
        return new GraphStore(this.root(), true);
    }

    /** In place of the real step: one file that shows what was handed over, and the list the cache looks for. */
    private Object make(
            final Path published, final PinnedFiles files, final FrontEnd frontEnd, final Path packed, final Path work)
            throws PackException {
        this.made.incrementAndGet();
        try {
            final List<String> held = new ArrayList<>();
            held.add(Files.readString(published.resolve("calls.bin.xz")));
            held.add(Files.readString(files.program()));
            held.add(Files.readString(files.libraries().getFirst()));
            held.add(Files.readString(files.runtime().resolve("release")));
            held.add(Files.readString(files.runtime().resolve("lib").resolve("modules")));
            held.add(Files.readString(frontEnd.classPath().getFirst()));
            final String text = String.join(", ", held);
            Files.createDirectory(packed);
            Files.writeString(packed.resolve("calls.txt"), text);
            Files.writeString(
                    packed.resolve("facts.txt"),
                    "# raw 3 facts 00\ncalls.txt\t" + text.length() + "\t"
                            + sha256(text.getBytes(StandardCharsets.UTF_8)) + "\n# end 1\n");
            return packed;
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "test", e);
        }
    }

    private void serve(final String path, final String content) {
        this.served.put(path, content.getBytes(StandardCharsets.UTF_8));
    }

    /** Puts the list of the files that are served now beside them, and gives its row for a lock file. */
    private LockFile.Pin release() throws StoreException {
        final List<ReleaseList.Entry> entries = List.of(
                this.entry(ReleaseList.Role.PUBLISHED, "contents.tsv", RELEASE + "contents.tsv"),
                this.entry(ReleaseList.Role.PUBLISHED, "calls.bin.xz", RELEASE + "calls.bin.xz"),
                this.entry(ReleaseList.Role.PROGRAM, "client.jar", "/game/client.jar"),
                this.entry(ReleaseList.Role.LIBRARY, "library.jar", "/game/library.jar"),
                this.entry(ReleaseList.Role.RUNTIME, "release", "/game/release"),
                this.entry(ReleaseList.Role.RUNTIME, "lib/modules", "/game/modules"),
                this.entry(ReleaseList.Role.SOLVER, "solver.jar", RELEASE + "solver.jar"));
        final String list = ReleaseList.write(GRAPH, entries);
        this.serve(RELEASE + "files.tsv", list);
        final byte[] bytes = list.getBytes(StandardCharsets.UTF_8);
        return new LockFile.Pin(GRAPH, bytes.length, sha256(bytes));
    }

    private ReleaseList.Entry entry(final ReleaseList.Role role, final String name, final String path) {
        final byte[] content = Objects.requireNonNull(this.served.get(path));
        final String address = path.startsWith(RELEASE)
                ? ReleaseList.SAME_RELEASE
                : this.address(path).toString();
        return new ReleaseList.Entry(role, name, address, content.length, sha256(content));
    }

    private URI address(final String path) {
        return URI.create("http://localhost:" + this.server.getAddress().getPort() + path);
    }

    private static String sha256(final byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (final NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
