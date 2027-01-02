package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.SolvedFormat.Family;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The solved-fact export's file format: a hand-built graph with every family filled, written, read and refused. */
class SolvedGraphFileTest {

    private static final List<String> KEY = List.of("client fixture", "solve x");

    @TempDir
    Path root;

    @Test
    void readsBackEveryFamilyOfAWrittenGraphAndReEncodesItByteForByte() throws IOException {
        final SolvedGraph graph = graph();
        final Path directory = this.root.resolve("26.3-solved");

        SolvedGraphFile.write(graph, directory);
        final SolvedGraph read = SolvedGraphFile.read(directory, KEY);

        assertSameGraph(read, graph);
        final Map<Family, byte[]> written = SolvedGraphFile.encode(graph);
        final Map<Family, byte[]> again = SolvedGraphFile.encode(read);
        for (final Family family : Family.values()) {
            assertThat(Files.readAllBytes(directory.resolve(family.file())))
                    .as(family.file() + " on disk")
                    .isEqualTo(written.get(family));
            assertThat(again.get(family)).as(family.file() + " re-encoded").isEqualTo(written.get(family));
        }
        try (var files = Files.list(directory)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .as("one file per family and nothing else")
                    .containsExactlyInAnyOrderElementsOf(
                            Arrays.stream(Family.values()).map(Family::file).toList());
        }
    }

    @Test
    void replacesAnEarlierExportAndLeavesNoTemporaryDirectory() throws IOException {
        final Path directory = this.root.resolve("26.3-solved");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("stale.bin"), "stale", StandardCharsets.UTF_8);
        Files.createDirectories(this.root.resolve("26.3-solved.tmp"));

        SolvedGraphFile.write(graph(), directory);

        assertThat(directory.resolve("stale.bin")).doesNotExist();
        assertThat(this.root.resolve("26.3-solved.tmp")).doesNotExist();
        assertSameGraph(SolvedGraphFile.read(directory), graph());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7})
    void streamsEveryFamilyToTheBytesOfTheEncodingWhateverTheBufferSize(final int bufferBytes) throws IOException {
        final Path directory = this.root.resolve("26.3-solved");

        SolvedGraphFile.write(graph(), directory, bufferBytes);

        final Map<Family, byte[]> encoded = SolvedGraphFile.encode(graph());
        for (final Family family : Family.values()) {
            assertThat(Files.readAllBytes(directory.resolve(family.file())))
                    .as(family.file() + " streamed through a buffer of " + bufferBytes)
                    .isEqualTo(encoded.get(family));
        }
    }

    @Test
    void verifiesAWrittenExportByReadingItBack() throws IOException {
        final Path directory = this.root.resolve("26.3-solved");
        SolvedGraphFile.write(graph(), directory);

        assertSameGraph(SolvedGraphFile.verify(directory), graph());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7})
    void verifiesEveryFieldOfEveryFamilyReadThroughABufferSmallerThanTheFamily(final int bufferBytes)
            throws IOException {
        final Path directory = this.root.resolve("26.3-solved");
        SolvedGraphFile.write(graph(), directory);
        for (final Family family : Family.values()) {
            assertThat(Files.size(directory.resolve(family.file())))
                    .as(family.file() + " is longer than the read buffer")
                    .isGreaterThan(bufferBytes);
        }

        assertSameGraph(SolvedGraphFile.verify(directory, bufferBytes), graph());
    }

    @Test
    void readsAFamilyFromItsSourceNeverMoreThanTheBufferAtOnce() {
        final byte[] edges =
                Objects.requireNonNull(SolvedGraphFile.encode(graph()).get(Family.EDGES));
        final int bufferBytes = 3;
        final RecordingStream source = new RecordingStream(edges);

        final SolvedFormat.In in = new SolvedFormat.In(Family.EDGES, source, edges.length, bufferBytes);
        final SolvedFormat.In whole = new SolvedFormat.In(Family.EDGES, edges);
        int varints = 0;
        for (int index = SolvedFormat.headerLine(Family.EDGES).length; index < edges.length; index++) {
            if ((edges[index] & 0x80) == 0) {
                varints++;
            }
        }
        assertThat(edges.length).as("the family is longer than the buffer").isGreaterThan(bufferBytes);
        for (int varint = 0; varint < varints; varint++) {
            assertThat(in.varint()).isEqualTo(whole.varint());
        }
        in.end();
        whole.end();

        assertThat(source.largestRead)
                .as("the most bytes asked of the source at once")
                .isEqualTo(bufferBytes);
        assertThat(source.delivered).as("every byte of the family read once").isEqualTo(edges.length);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void refusesAShorterOrLongerFamilyForItsDigestAndLeavesNoFileOpen(final int change) throws IOException {
        for (final Family family : Family.values()) {
            if (family == Family.HEADER) {
                continue;
            }
            final Path directory = this.root.resolve("solved-" + family.name() + change);
            SolvedGraphFile.write(graph(), directory);
            final Path file = directory.resolve(family.file());
            final byte[] bytes = Files.readAllBytes(file);
            Files.write(file, Arrays.copyOf(bytes, bytes.length + change));

            assertThatThrownBy(() -> SolvedGraphFile.read(directory, 2))
                    .as(family.file())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(family.file() + " differs from its digest");
            for (final Family other : Family.values()) {
                Files.delete(directory.resolve(other.file()));
            }
        }
    }

    @Test
    void refusesAFamilyWhoseSourceGoesOnAfterItsLength() {
        final byte[] edges =
                new SolvedFormat.Out(Family.EDGES).varint(300).text("ab").toByteArray();
        final SolvedFormat.In in = new SolvedFormat.In(
                Family.EDGES, new ByteArrayInputStream(Arrays.copyOf(edges, edges.length + 1)), edges.length, 2);

        assertThat(in.varint()).isEqualTo(300);
        assertThat(in.text()).isEqualTo("ab");
        assertThatThrownBy(in::end)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bytes after the last record of edges.bin");
    }

    @Test
    void refusesAFamilyWhoseSourceEndsBeforeItsLength() {
        final byte[] edges =
                new SolvedFormat.Out(Family.EDGES).varint(300).text("ab").toByteArray();
        final SolvedFormat.In in =
                new SolvedFormat.In(Family.EDGES, new ByteArrayInputStream(edges), edges.length + 1L, 2);

        assertThat(in.varint()).isEqualTo(300);
        assertThat(in.text()).isEqualTo("ab");
        assertThatThrownBy(in::varint)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("edges.bin is truncated");
    }

    /** A family's bytes as a source that records the largest read asked of it and the bytes it delivered. */
    private static final class RecordingStream extends ByteArrayInputStream {

        private int largestRead;
        private long delivered;

        RecordingStream(final byte[] bytes) {
            super(bytes);
        }

        @Override
        public synchronized int read(final byte[] target, final int offset, final int length) {
            this.largestRead = Math.max(this.largestRead, length);
            final int read = super.read(target, offset, length);
            if (read > 0) {
                this.delivered += read;
            }
            return read;
        }

        @Override
        public synchronized int read() {
            this.largestRead = Math.max(this.largestRead, 1);
            final int read = super.read();
            if (read >= 0) {
                this.delivered++;
            }
            return read;
        }
    }

    @Test
    void refusesInVerifyAnExportThatReadsButDoesNotEncodeAgainToItsFiles() throws IOException {
        final Path directory = this.root.resolve("26.3-solved");
        SolvedGraphFile.write(graph(), directory);
        writeFormatInTwoBytes(directory);

        assertSameGraph(SolvedGraphFile.read(directory), graph());
        assertThatThrownBy(() -> SolvedGraphFile.verify(directory))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not encode again to the bytes of its files");
    }

    @Test
    void aGraphWrittenBeforeItsExportIsVerifiedIsNotCurrent() throws IOException {
        final Path out = this.root.resolve("26.3");
        final List<String> key = List.of("client 00", "format x");

        new CallGraphWriter().writePending(out, key);

        assertThat(CallGraphKey.isCurrent(out, key))
                .as("a graph whose export was not verified yet, as a run stopped before verifying leaves it, is not"
                        + " current")
                .isFalse();
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
        assertThat(Files.readString(out.resolve(CallGraphWriter.PENDING_KEY), StandardCharsets.UTF_8))
                .isEqualTo("client 00\nformat x\n");
    }

    @Test
    void makesTheCallGraphCurrentOnlyAfterItsExportIsVerified() throws IOException {
        final Path out = this.root.resolve("26.3");
        Files.createDirectories(out);
        Files.writeString(
                out.resolve(CallGraphWriter.PENDING_KEY), "client fixture\nsolve x\n", StandardCharsets.UTF_8);
        SolvedGraphFile.write(graph(), this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX));
        assertThat(CallGraphKey.isCurrent(out, KEY)).isFalse();

        CallGraphRun.verifyExport(out);

        assertThat(CallGraphKey.isCurrent(out, KEY)).isTrue();
        assertThat(out.resolve(CallGraphWriter.PENDING_KEY)).doesNotExist();
    }

    @Test
    void theVerifyModeMakesASolvedGraphCurrent() throws IOException {
        final Path out = this.root.resolve("26.3");
        Files.createDirectories(out);
        Files.writeString(
                out.resolve(CallGraphWriter.PENDING_KEY), "client fixture\nsolve x\n", StandardCharsets.UTF_8);
        SolvedGraphFile.write(graph(), this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX));

        CallGraphRun.main(new String[] {"verify", out.toString()});

        assertThat(CallGraphKey.isCurrent(out, KEY)).isTrue();
        assertThat(out.resolve(CallGraphWriter.PENDING_KEY)).doesNotExist();
    }

    @Test
    void aRefusedVerifyModeLeavesNoKey() throws IOException {
        final Path out = this.root.resolve("26.3");
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        Files.createDirectories(out);
        Files.writeString(pending, "client fixture\nsolve y\n", StandardCharsets.UTF_8);
        SolvedGraphFile.write(graph(), this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX));

        assertThatThrownBy(() -> CallGraphRun.main(new String[] {"verify", out.toString()}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refused");
        assertThat(pending).doesNotExist();
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
        assertThat(this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX)).doesNotExist();
    }

    @Test
    void theVerifyModeLeavesACurrentGraphWithoutAPendingKeyAsItIs() throws IOException {
        final Path out = this.root.resolve("26.3");
        final Path export = this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX);
        Files.createDirectories(out);
        Files.writeString(out.resolve(CallGraphWriter.KEY), "client fixture\nsolve x\n", StandardCharsets.UTF_8);
        SolvedGraphFile.write(graph(), export);
        final List<Path> before;
        try (var files = Files.list(export)) {
            before = files.sorted().toList();
        }

        CallGraphRun.main(new String[] {"verify", out.toString()});

        assertThat(CallGraphKey.isCurrent(out, KEY)).isTrue();
        try (var files = Files.list(export)) {
            assertThat(files.sorted().toList()).isEqualTo(before);
        }
    }

    @Test
    void theVerifyModeTakesOnlyTheGraphsDirectory() {
        assertThatThrownBy(() -> CallGraphRun.main(new String[] {"verify"}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("verify out");
        assertThatThrownBy(() -> CallGraphRun.main(new String[] {"verify", "a", "b"}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("verify out");
    }

    @Test
    void refusesAnExportWrittenUnderAnotherKeyThanTheCallGraphs() throws IOException {
        final Path out = this.root.resolve("26.3");
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        Files.createDirectories(out);
        Files.writeString(pending, "client fixture\nsolve y\n", StandardCharsets.UTF_8);
        SolvedGraphFile.write(graph(), this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX));

        assertThatThrownBy(() -> CallGraphRun.verifyExport(out))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refused")
                .cause()
                .hasMessageContaining("not the call graph's");
        assertThat(pending).doesNotExist();
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
    }

    @Test
    void refusesToVerifyWhenTheAnalysisWroteNoPendingKey() throws IOException {
        final Path out = this.root.resolve("26.3");
        Files.createDirectories(out);
        SolvedGraphFile.write(graph(), this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX));

        assertThatThrownBy(() -> CallGraphRun.verifyExport(out))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without writing the call graph");
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
    }

    @Test
    void movesARefusedExportAsideAfterTheRun() throws IOException {
        final Path out = this.root.resolve("26.3");
        final Path export = this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX);
        final Path refused = this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX + ".refused");
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        final Path key = out.resolve(CallGraphWriter.KEY);
        Files.createDirectories(out);
        Files.writeString(pending, "client fixture\nsolve x\n", StandardCharsets.UTF_8);
        SolvedGraphFile.write(graph(), export);
        writeFormatInTwoBytes(export);
        Files.createDirectories(refused);
        Files.writeString(refused.resolve("stale.bin"), "stale", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> CallGraphRun.verifyExport(out))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refused");
        assertThat(key)
                .as("a refused export leaves no call graph that a later run takes as current")
                .doesNotExist();
        assertThat(pending).doesNotExist();
        assertThat(export).doesNotExist();
        assertThat(refused.resolve("stale.bin")).doesNotExist();
        assertThat(refused.resolve(Family.HEADER.file())).exists();
    }

    @Test
    void anExportThatCannotBeReadAlsoRemovesTheCallGraphsKey() throws IOException {
        final Path out = this.root.resolve("26.3");
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        Files.createDirectories(out);
        Files.writeString(pending, "client fixture\nsolve x\n", StandardCharsets.UTF_8);
        final Path export = this.root.resolve("26.3" + SolvedFormat.DIRECTORY_SUFFIX);
        SolvedGraphFile.write(graph(), export);
        Files.delete(export.resolve(Family.PTS.file()));

        assertThatThrownBy(() -> CallGraphRun.verifyExport(out))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refused");
        assertThat(pending).doesNotExist();
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
    }

    /**
     * Rewrites the header's format number as a varint of two bytes, which reads as the same number but is not the
     * one-byte varint the writer gives.
     */
    private static void writeFormatInTwoBytes(final Path directory) throws IOException {
        final Path file = directory.resolve(Family.HEADER.file());
        final byte[] header = Files.readAllBytes(file);
        final int format = SolvedFormat.headerLine(Family.HEADER).length;
        assertThat(header[format]).isEqualTo((byte) SolvedFormat.FORMAT);
        final byte[] longer = new byte[header.length + 1];
        System.arraycopy(header, 0, longer, 0, format);
        longer[format] = (byte) (SolvedFormat.FORMAT | 0x80);
        longer[format + 1] = 0;
        System.arraycopy(header, format + 1, longer, format + 2, header.length - format - 1);
        Files.write(file, longer);
    }

    @Test
    void refusesAnExportWrittenUnderAnotherSolveKey() throws IOException {
        final Path directory = this.root.resolve("solved");
        SolvedGraphFile.write(graph(), directory);

        assertThatThrownBy(() -> SolvedGraphFile.read(directory, List.of("client fixture", "solve y")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("solve key");
    }

    @Test
    void refusesAHeaderThatIsNotTheExportsFirstLine() throws IOException {
        final Path directory = this.root.resolve("solved");
        SolvedGraphFile.write(graph(), directory);
        final byte[] header = Files.readAllBytes(directory.resolve(Family.HEADER.file()));
        header[SolvedFormat.MAGIC.length() - 1] = 'X';
        Files.write(directory.resolve(Family.HEADER.file()), header);

        assertThatThrownBy(() -> SolvedGraphFile.read(directory))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not the solved export family header.bin");
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void refusesAnExportOfAnotherFormat(final int offset) throws IOException {
        final Path directory = this.root.resolve("solved");
        SolvedGraphFile.write(graph(), directory);
        final byte[] header = Files.readAllBytes(directory.resolve(Family.HEADER.file()));
        final int format = SolvedFormat.headerLine(Family.HEADER).length;
        assertThat(header[format]).isEqualTo((byte) SolvedFormat.FORMAT);
        header[format] = (byte) (SolvedFormat.FORMAT + offset);
        Files.write(directory.resolve(Family.HEADER.file()), header);

        assertThatThrownBy(() -> SolvedGraphFile.read(directory))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("solved export format " + (SolvedFormat.FORMAT + offset));
    }

    @Test
    void refusesAnExportWithAMissingFamily() throws IOException {
        final Path directory = this.root.resolve("solved");
        SolvedGraphFile.write(graph(), directory);
        Files.delete(directory.resolve(Family.PTS.file()));

        assertThatThrownBy(() -> SolvedGraphFile.read(directory))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has no family pts.bin");
    }

    @Test
    void refusesAFamilyWhoseBytesDifferFromItsDigestInTheHeader() throws IOException {
        for (final Family family : Family.values()) {
            if (family == Family.HEADER) {
                continue;
            }
            final Path directory = this.root.resolve("solved-" + family.name());
            SolvedGraphFile.write(graph(), directory);
            final byte[] bytes = Files.readAllBytes(directory.resolve(family.file()));
            bytes[bytes.length - 1] ^= 1;
            Files.write(directory.resolve(family.file()), bytes);

            assertThatThrownBy(() -> SolvedGraphFile.read(directory))
                    .as(family.file())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(family.file() + " differs from its digest");
        }
    }

    @Test
    void refusesATruncatedFamilyAndOneWithBytesAfterItsLastRecord() {
        final byte[] whole =
                new SolvedFormat.Out(Family.EDGES).varint(300).text("ab").toByteArray();

        final SolvedFormat.In truncated = new SolvedFormat.In(Family.EDGES, Arrays.copyOf(whole, whole.length - 1));
        assertThat(truncated.varint()).isEqualTo(300);
        assertThatThrownBy(truncated::text)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("edges.bin is truncated");
        final SolvedFormat.In cutInsideAVarint = new SolvedFormat.In(
                Family.EDGES, Arrays.copyOf(whole, SolvedFormat.headerLine(Family.EDGES).length + 1));
        assertThatThrownBy(cutInsideAVarint::varint)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("truncated");

        final byte[] longer = Arrays.copyOf(whole, whole.length + 1);
        final SolvedFormat.In trailing = new SolvedFormat.In(Family.EDGES, longer);
        assertThat(trailing.varint()).isEqualTo(300);
        assertThat(trailing.text()).isEqualTo("ab");
        assertThatThrownBy(trailing::end)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bytes after the last record of edges.bin");
    }

    @Test
    void refusesAFamilyFileUnderAnotherFamilysFirstLine() {
        final byte[] edges = new SolvedFormat.Out(Family.EDGES).varint(0).toByteArray();

        assertThatThrownBy(() -> new SolvedFormat.In(Family.NODES, edges))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not the solved export family nodes.bin");
    }

    /** A graph that fills every family and every column, with absent references and a crc above the int range. */
    private static SolvedGraph graph() {
        final int none = SolvedGraph.NONE;
        final int entry = SolvedGraph.CLIENT | SolvedGraph.ENTRY | SolvedGraph.REACHED;
        final int client = SolvedGraph.CLIENT | SolvedGraph.REACHED;
        final SolvedGraph.Program program = new SolvedGraph.Program(
                new String[] {"a/A#m()V", "a/A#n()V", "b/B#<init>()V"},
                new int[] {entry, client, SolvedGraph.REACHED},
                new int[] {7, 2, -5, 3, 1, 12345, 0, 0, 0},
                new String[] {"c/Gone"});
        final SolvedGraph.Edges edges = new SolvedGraph.Edges(
                new SolvedGraph.Rows(new int[] {0, 2, 3, 3, 3}, new int[] {
                    SolvedGraph.siteRef(0, true), SolvedGraph.siteRef(2, false), SolvedGraph.siteRef(3, false)
                }),
                new int[] {none, 0, 1},
                new SolvedGraph.Rows(new int[] {0, 1, 3, 4}, new int[] {3, 1, 2, 3}),
                new int[] {SolvedGraph.UPCALL_EDGE, 1, 1, 2});
        final SolvedGraph.Receivers receivers = new SolvedGraph.Receivers(
                new SolvedGraph.Rows(new int[] {0, 1, 3}, new int[] {0, 0, 1}),
                new SolvedGraph.Sites(new int[] {0, SolvedGraph.siteRef(2, false)}));
        final SolvedGraph.Graph calls = new SolvedGraph.Graph(
                new String[] {"[]", "[new b.B at a/A#m()V]"},
                new int[] {0, 1, 1, 2},
                new int[] {0, 0, 1, 0},
                edges,
                receivers);
        final SolvedGraph.Objects objects = new SolvedGraph.Objects(
                new String[] {"b.B", "java.lang.Object"},
                new int[] {SolvedGraph.ObjectKind.NEW.number(), SolvedGraph.ObjectKind.MERGED.number()},
                new String[] {"", "EntryReceiver"},
                new int[] {0, none},
                new int[] {0, SolvedGraph.RECEIVER},
                new SolvedGraph.Rows(new int[] {0, 0, 2}, new int[] {0, 1}),
                new SolvedGraph.Sites(new int[] {0, SolvedGraph.siteRef(0, false), none, 0}));
        final SolvedGraph.Synthetic synthetic = new SolvedGraph.Synthetic(
                new String[] {"java.lang.String"},
                new int[] {0},
                new int[] {2},
                new String[] {"java.lang.Object#java.lang.String toString()"},
                new int[] {none},
                new SolvedGraph.Rows(new int[] {0, 3}, new int[] {
                    SolvedGraph.Synthetic.varRef(0, true), none, SolvedGraph.Synthetic.varRef(2, false)
                }),
                new SolvedGraph.Sites(new int[] {0, SolvedGraph.siteRef(2, false)}));
        final SolvedGraph.Plugins plugins = new SolvedGraph.Plugins(
                new SolvedGraph.Sites(new int[] {0, SolvedGraph.siteRef(2, false)}),
                new SolvedGraph.Sites(new int[] {1, SolvedGraph.siteRef(3, false)}),
                List.of("no record class"),
                new SolvedGraph.Sites(new int[] {1, SolvedGraph.siteRef(4, false)}),
                new SolvedGraph.Sites(new int[] {1, SolvedGraph.siteRef(3, false)}),
                new SolvedGraph.Sites(new int[] {0, SolvedGraph.siteRef(2, false)}),
                new SolvedGraph.Rows(new int[] {0, 2}, new int[] {1, 2}),
                new SolvedGraph.Sites(new int[] {2, 5}),
                new SolvedGraph.Sites(new int[] {0, 7, 2, 3}));
        return new SolvedGraph(
                new SolvedGraph.Header(KEY, true, 3),
                program,
                calls,
                objects,
                new SolvedGraph.Sites(new int[] {1, SolvedGraph.siteRef(3, false)}),
                synthetic,
                plugins);
    }

    private static void assertSameGraph(final SolvedGraph actual, final SolvedGraph expected) {
        assertThat(actual.header()).isEqualTo(expected.header());
        assertThat(actual.program().methodKeys()).isEqualTo(expected.program().methodKeys());
        assertThat(actual.program().methodFlags()).isEqualTo(expected.program().methodFlags());
        assertThat(actual.program().fingerprints()).isEqualTo(expected.program().fingerprints());
        assertThat(actual.program().phantoms()).isEqualTo(expected.program().phantoms());
        final SolvedGraph.Graph graph = actual.graph();
        assertThat(graph.contexts()).isEqualTo(expected.graph().contexts());
        assertThat(graph.nodeMethods()).isEqualTo(expected.graph().nodeMethods());
        assertThat(graph.nodeContexts()).isEqualTo(expected.graph().nodeContexts());
        assertSameRows(graph.edges().sites(), expected.graph().edges().sites());
        assertThat(graph.edges().siteReceivers())
                .isEqualTo(expected.graph().edges().siteReceivers());
        assertSameRows(graph.edges().callees(), expected.graph().edges().callees());
        assertThat(graph.edges().edgeFlags()).isEqualTo(expected.graph().edges().edgeFlags());
        assertSameRows(graph.receivers().sets(), expected.graph().receivers().sets());
        assertSameSites(
                graph.receivers().heldResults(), expected.graph().receivers().heldResults());
        final SolvedGraph.Objects objects = actual.objects();
        assertThat(objects.types()).isEqualTo(expected.objects().types());
        assertThat(objects.kinds()).isEqualTo(expected.objects().kinds());
        assertThat(objects.descriptors()).isEqualTo(expected.objects().descriptors());
        assertThat(objects.containers()).isEqualTo(expected.objects().containers());
        assertThat(objects.flags()).isEqualTo(expected.objects().flags());
        assertSameRows(objects.parts(), expected.objects().parts());
        assertSameSites(objects.allocations(), expected.objects().allocations());
        assertSameSites(actual.unresolved(), expected.unresolved());
        final SolvedGraph.Synthetic synthetic = actual.synthetic();
        assertThat(synthetic.varTypes()).isEqualTo(expected.synthetic().varTypes());
        assertThat(synthetic.containers()).isEqualTo(expected.synthetic().containers());
        assertThat(synthetic.kinds()).isEqualTo(expected.synthetic().kinds());
        assertThat(synthetic.methodRefs()).isEqualTo(expected.synthetic().methodRefs());
        assertThat(synthetic.lines()).isEqualTo(expected.synthetic().lines());
        assertSameRows(synthetic.vars(), expected.synthetic().vars());
        assertSameSites(synthetic.origins(), expected.synthetic().origins());
        final SolvedGraph.Plugins plugins = actual.plugins();
        assertSameSites(plugins.modelled(), expected.plugins().modelled());
        assertSameSites(plugins.refused(), expected.plugins().refused());
        assertThat(plugins.refusals()).isEqualTo(expected.plugins().refusals());
        assertSameSites(plugins.unresolvedHandles(), expected.plugins().unresolvedHandles());
        assertSameSites(plugins.unknownClasses(), expected.plugins().unknownClasses());
        assertSameSites(plugins.registering(), expected.plugins().registering());
        assertSameRows(plugins.callbacks(), expected.plugins().callbacks());
        assertSameSites(plugins.dropped(), expected.plugins().dropped());
        assertSameSites(plugins.falseInstanceOf(), expected.plugins().falseInstanceOf());
    }

    private static void assertSameRows(final SolvedGraph.Rows actual, final SolvedGraph.Rows expected) {
        assertThat(actual.starts()).isEqualTo(expected.starts());
        assertThat(actual.values()).isEqualTo(expected.values());
    }

    private static void assertSameSites(final SolvedGraph.Sites actual, final SolvedGraph.Sites expected) {
        assertThat(actual.size()).isEqualTo(expected.size());
        for (int entry = 0; entry < expected.size(); entry++) {
            assertThat(actual.method(entry)).as("method of site " + entry).isEqualTo(expected.method(entry));
            assertThat(actual.ref(entry)).as("reference of site " + entry).isEqualTo(expected.ref(entry));
        }
    }
}
