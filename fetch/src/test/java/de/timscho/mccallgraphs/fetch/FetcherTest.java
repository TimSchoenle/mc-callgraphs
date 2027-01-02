package de.timscho.mccallgraphs.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Files from a server of this machine, right and wrong in every way a file can be. */
class FetcherTest {

    private static final byte[] CONTENT = "the content of the file".getBytes(StandardCharsets.UTF_8);

    @TempDir
    private Path folder;

    private HttpServer server;
    private ExecutorService threads;
    private final AtomicInteger asked = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.threads = Executors.newCachedThreadPool();
        this.server.setExecutor(this.threads);
        this.server.start();
    }

    @AfterEach
    void stop() {
        this.server.stop(0);
        this.threads.shutdownNow();
    }

    @Test
    void aRightFileGetsItsName() throws IOException, InterruptedException {
        this.serve("/file", CONTENT);

        assertThat(fetcher().fetch(this.wanted("/file"), this.target())).isTrue();

        assertThat(this.target()).hasBinaryContent(CONTENT);
        assertThat(this.files()).containsExactly("file");
    }

    @Test
    void aRightFileThatIsThereNeedsNoNetwork() throws IOException, InterruptedException {
        Files.write(this.target(), CONTENT);
        final WantedFile wanted = this.wanted("/file");
        this.server.stop(0);

        assertThat(fetcher().fetch(wanted, this.target())).isFalse();
    }

    @Test
    void aWrongFileThatIsThereIsReplaced() throws IOException, InterruptedException {
        this.serve("/file", CONTENT);
        Files.write(this.target(), damaged());

        assertThat(fetcher().fetch(this.wanted("/file"), this.target())).isTrue();

        assertThat(this.target()).hasBinaryContent(CONTENT);
    }

    @Test
    void aChangedByteIsRefused() {
        this.serve("/file", damaged());

        this.assertRefused(this.wanted("/file"), fetcher(), "has the checksum");
    }

    @Test
    void everyChecksumCounts() {
        this.serve("/file", CONTENT);
        final WantedFile wanted = new WantedFile(
                this.address("/file"),
                CONTENT.length,
                List.of(checksum(Checksum.Algorithm.SHA_1), Checksum.sha256("0".repeat(64))));

        this.assertRefused(wanted, fetcher(), "has the checksum");
    }

    @Test
    void aShortFileIsRefused() {
        this.serve("/file", "the content".getBytes(StandardCharsets.UTF_8));

        this.assertRefused(this.wanted("/file"), fetcher(), "has 11 bytes");
    }

    @Test
    void aLongerFileIsRefused() {
        this.serve("/file", "the content of the file and more".getBytes(StandardCharsets.UTF_8));

        this.assertRefused(this.wanted("/file"), fetcher(), "is longer than the 23 bytes");
    }

    @Test
    void aMissingFileIsRefused() {
        this.assertRefused(this.wanted("/file"), fetcher(), "the server answers 404");
    }

    @Test
    void withoutANetworkTheMessageNamesFileAndAddress() {
        final WantedFile wanted = this.wanted("/file");
        this.server.stop(0);

        this.assertRefused(wanted, fetcher(), wanted.address().toString());
        this.assertRefused(wanted, fetcher(), this.target().toString());
    }

    @Test
    void aRedirectIsRefused() {
        this.serve("/file", CONTENT);
        this.redirect("/old", this.address("/file"));

        this.assertRefused(this.wanted("/old"), fetcher(), "which is not allowed");
    }

    @Test
    void aRedirectToANamedHostIsFollowed() throws IOException, InterruptedException {
        this.serve("/file", CONTENT);
        this.redirect("/old", this.address("/file"));

        assertThat(fetcher(this.address("/file").getHost()).fetch(this.wanted("/old"), this.target()))
                .isTrue();
    }

    @Test
    void aRedirectToAnotherHostIsRefused() {
        this.redirect("/old", URI.create("http://other.invalid/file"));

        this.assertRefused(
                this.wanted("/old"), fetcher(this.address("/old").getHost()), "leads to http://other.invalid/file");
    }

    @Test
    void aRedirectToAnotherSchemeIsRefused() {
        this.redirect("/old", URI.create("ftp://other.invalid/file"));

        this.assertRefused(this.wanted("/old"), fetcher("other.invalid"), "leads to ftp://other.invalid/file");
    }

    @Test
    void redirectsInACircleEnd() {
        this.redirect("/old", this.address("/old"));

        this.assertRefused(this.wanted("/old"), fetcher(this.address("/old").getHost()), "more than 5 times");
    }

    @Test
    void plainHttpIsRefusedOutsideOfTests() {
        this.serve("/file", CONTENT);

        this.assertRefused(this.wanted("/file"), new Fetcher(Set.of()), "not an address of https");
        assertThat(this.asked).hasValue(0);
    }

    @Test
    void manyAtOnceAllEndWithTheRightFile() throws Exception {
        this.serve("/file", CONTENT);
        final List<Future<Boolean>> all = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            all.add(this.threads.submit(() -> fetcher().fetch(this.wanted("/file"), this.target())));
        }
        for (final Future<Boolean> one : all) {
            one.get();
        }

        assertThat(this.target()).hasBinaryContent(CONTENT);
        assertThat(this.files()).containsExactly("file");
    }

    @Test
    void aFileWithoutAChecksumIsRefused() {
        final URI address = this.address("/file");

        assertThatThrownBy(() -> new WantedFile(address, 1, List.of())).hasMessageContaining("no checksum");
        assertThatThrownBy(() -> Checksum.sha1("abc")).hasMessageContaining("no SHA-1 checksum");
    }

    @Test
    void aListIsReadUpToItsLimit() throws IOException, InterruptedException {
        this.serve("/list", CONTENT);

        assertThat(fetcher().list(this.address("/list"), CONTENT.length)).isEqualTo(CONTENT);
        assertThatThrownBy(() -> fetcher().list(this.address("/list"), CONTENT.length - 1))
                .isInstanceOf(FetchException.class)
                .hasMessageContaining("is longer than");
    }

    @Test
    void aListThatIsNotThereIsRefused() {
        this.serve("/file", CONTENT);

        assertThatThrownBy(() -> fetcher().list(this.address("/list"), CONTENT.length))
                .isInstanceOf(FetchException.class)
                .hasMessageContaining("the server answers 404");
    }

    private static Fetcher fetcher(final String... hosts) {
        return new Fetcher("http", Set.of(hosts));
    }

    private static byte[] damaged() {
        final byte[] damaged = CONTENT.clone();
        damaged[3] ^= 1;
        return damaged;
    }

    private void assertRefused(final WantedFile wanted, final Fetcher fetcher, final String reason) {
        assertThatThrownBy(() -> fetcher.fetch(wanted, this.target()))
                .isInstanceOf(FetchException.class)
                .hasMessageContaining(reason);
        assertThat(this.folder).isEmptyDirectory();
    }

    private Path target() {
        return this.folder.resolve("file");
    }

    private List<String> files() throws IOException {
        try (Stream<Path> found = Files.list(this.folder)) {
            return found.map(file -> file.getFileName().toString()).toList();
        }
    }

    private WantedFile wanted(final String path) {
        return new WantedFile(
                this.address(path),
                CONTENT.length,
                List.of(checksum(Checksum.Algorithm.SHA_1), checksum(Checksum.Algorithm.SHA_256)));
    }

    /** The checksum of the right content. */
    private static Checksum checksum(final Checksum.Algorithm algorithm) {
        return new Checksum(
                algorithm, HexFormat.of().formatHex(algorithm.digest().digest(CONTENT)));
    }

    private URI address(final String path) {
        final InetSocketAddress at = this.server.getAddress();
        return URI.create("http://" + at.getAddress().getHostAddress() + ":" + at.getPort() + path);
    }

    private void serve(final String path, final byte[] content) {
        this.server.createContext(path, exchange -> {
            this.asked.incrementAndGet();
            try (exchange) {
                exchange.sendResponseHeaders(200, content.length);
                exchange.getResponseBody().write(content);
            }
        });
    }

    private void redirect(final String path, final URI to) {
        this.server.createContext(path, exchange -> {
            this.asked.incrementAndGet();
            try (exchange) {
                exchange.getResponseHeaders().set("Location", to.toString());
                exchange.sendResponseHeaders(302, -1);
            }
        });
    }
}
