package de.timscho.mccallgraphs.solve;

import de.timscho.mccallgraphs.solve.SolvedFormat.Family;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Writes and reads a {@link SolvedGraph} as the solved-fact export of {@link SolvedFormat}. The header family names
 * the export format, the solve key, the context mode, the reached method count and, per other family, its record
 * count and sha256; a reader refuses a family of another format, a missing or truncated family, one with bytes after
 * its last record, and one whose digest or record count differs from the header. The texts of all families are one
 * sorted string table, so equal graphs give byte-identical files.
 */
final class SolvedGraphFile {

    /** The bits below a callee's node id in an edge record: the edge's flags. */
    private static final int FLAG_BITS = 4;

    private static final int FLAG_MASK = (1 << FLAG_BITS) - 1;

    /**
     * The threads that encode the families. The edge family is the largest by far and bounds the time; a few threads
     * encode the others in its shadow.
     */
    private static final int ENCODERS = 4;

    private SolvedGraphFile() {}

    /**
     * Writes a graph into a directory, replacing it: the families into a sibling {@code .tmp} directory, each streamed
     * to its file through its digest on one of a few threads and forced to the disk, the header last on the calling
     * thread, then the directory moved into place in one step, so a failure never leaves a partial export under the
     * directory's name. No family is held in memory whole.
     *
     * @param graph the graph
     * @param directory the export directory
     * @throws IOException if a file cannot be written or the directory not moved
     */
    static void write(final SolvedGraph graph, final Path directory) throws IOException {
        write(graph, directory, SolvedFormat.Out.BUFFER_BYTES);
    }

    /**
     * Writes a graph as {@link #write(SolvedGraph, Path)} does, with a given write buffer per family.
     *
     * @param graph the graph
     * @param directory the export directory
     * @param bufferBytes the bytes each family gathers before it writes them, at least 1
     * @throws IOException if a file cannot be written or the directory not moved
     */
    static void write(final SolvedGraph graph, final Path directory, final int bufferBytes) throws IOException {
        final Path temporary = directory.resolveSibling(directory.getFileName() + ".tmp");
        deleteFlat(temporary);
        Files.createDirectories(temporary);
        final byte[] header = encodeFamilies(graph, temporary, bufferBytes);
        writeForced(temporary.resolve(Family.HEADER.file()), header);
        deleteFlat(directory);
        Files.move(temporary, directory, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Reads an export back and checks that the graph it holds encodes again to the bytes on disk: the families stream
     * through their digests only, and the header they give must equal the header file. As {@link #read(Path)} checked
     * each family against its digest in that header, an equal header means every family encodes again byte for byte.
     *
     * @param directory the export directory
     * @return the graph the export holds
     * @throws IOException if a file cannot be read
     * @throws IllegalStateException if the export is unreadable as in {@link #read(Path)} or does not encode again to
     *     its files
     */
    static SolvedGraph verify(final Path directory) throws IOException {
        return verify(directory, SolvedFormat.In.BUFFER_BYTES);
    }

    /**
     * Verifies an export as {@link #verify(Path)} does, reading each family through a given read buffer.
     *
     * @param directory the export directory
     * @param bufferBytes the most bytes of a family read at once, at least 1
     * @return the graph the export holds
     * @throws IOException if a file cannot be read
     * @throws IllegalStateException as {@link #verify(Path)}
     */
    static SolvedGraph verify(final Path directory, final int bufferBytes) throws IOException {
        final SolvedGraph graph = read(directory, bufferBytes);
        final byte[] header = encodeFamilies(graph, null, SolvedFormat.Out.BUFFER_BYTES);
        if (!Arrays.equals(header, Files.readAllBytes(directory.resolve(Family.HEADER.file())))) {
            throw new IllegalStateException(
                    "the solved export " + directory + " does not encode again to the bytes of its files");
        }
        return graph;
    }

    /**
     * Reads a graph from an export directory. Each family streams from its file, first through its digest alone and
     * then through a read buffer of {@link SolvedFormat.In#BUFFER_BYTES} to be decoded, so no family is held in memory
     * whole and a family of any length reads.
     *
     * @param directory the export directory
     * @return the graph
     * @throws IOException if a file cannot be read
     * @throws IllegalStateException if a family is missing, of another format, truncated or differs from the header
     */
    static SolvedGraph read(final Path directory) throws IOException {
        return read(directory, SolvedFormat.In.BUFFER_BYTES);
    }

    /**
     * Reads a graph as {@link #read(Path)} does, through a given read buffer per family. Every family is first streamed
     * through its digest alone and compared with the header, so a corrupt family is refused before any of its counts
     * sizes an allocation; only then are the families decoded, one open at a time.
     *
     * @param directory the export directory
     * @param bufferBytes the most bytes of a family read at once, at least 1
     * @return the graph
     * @throws IOException if a file cannot be read
     * @throws IllegalStateException as {@link #read(Path)}
     */
    static SolvedGraph read(final Path directory, final int bufferBytes) throws IOException {
        final byte[] header;
        try {
            header = Files.readAllBytes(directory.resolve(Family.HEADER.file()));
        } catch (final NoSuchFileException e) {
            throw new IllegalStateException(
                    "the solved export " + directory + " has no family " + Family.HEADER.file(), e);
        }
        final Readers in = new Readers(directory, bufferBytes);
        try {
            final SolvedGraph.Header parsed = in.header(header);
            in.requireDigests();
            final SolvedGraph graph = decode(parsed, in);
            in.requireClosed();
            return graph;
        } catch (final UncheckedIOException e) {
            final IOException cause = Objects.requireNonNull(e.getCause(), "an unchecked I/O failure has a cause");
            in.release(cause);
            throw cause;
        } catch (final IOException | RuntimeException | Error e) {
            in.release(e);
            throw e;
        }
    }

    /**
     * Reads a graph from an export directory and refuses one written under another solve key.
     *
     * @param directory the export directory
     * @param key the solve key lines the reader expects
     * @return the graph
     * @throws IOException if a file cannot be read
     * @throws IllegalStateException if the export is unreadable as in {@link #read(Path)} or its key differs
     */
    static SolvedGraph read(final Path directory, final List<String> key) throws IOException {
        final SolvedGraph graph = read(directory);
        if (!graph.header().key().equals(key)) {
            throw new IllegalStateException("the solved export " + directory + " was written under the solve key "
                    + graph.header().key() + ", not " + key);
        }
        return graph;
    }

    /**
     * Encodes a graph into the bytes of each family's file.
     *
     * @param graph the graph
     * @return per family its file's bytes, in family order
     */
    static Map<Family, byte[]> encode(final SolvedGraph graph) {
        final Strings strings = Strings.of(graph);
        final Map<Family, byte[]> files = new EnumMap<>(Family.class);
        final Map<Family, Long> records = new EnumMap<>(Family.class);
        final Map<Family, String> digests = new EnumMap<>(Family.class);
        for (final Family family : Family.values()) {
            if (family != Family.HEADER) {
                final SolvedFormat.Out out = new SolvedFormat.Out(family);
                records.put(family, encodeFamily(family, graph, strings, out));
                final byte[] bytes = out.toByteArray();
                files.put(family, bytes);
                digests.put(family, sha256(bytes));
            }
        }
        files.put(Family.HEADER, header(graph.header(), records, digests));
        return files;
    }

    /**
     * Encodes every family but the header through its digest, each on one of a few threads, into its file in a
     * directory or, without one, nowhere; then encodes the header from the families' record counts and digests.
     *
     * @param graph the graph
     * @param directory the directory to create the families' files in, or {@code null} to only digest them
     * @param bufferBytes the bytes each family gathers before it writes them
     * @return the header's bytes
     * @throws IOException if a file cannot be written
     */
    private static byte[] encodeFamilies(final SolvedGraph graph, final @Nullable Path directory, final int bufferBytes)
            throws IOException {
        final Strings strings = Strings.of(graph);
        final Map<Family, Future<Encoded>> pending = new EnumMap<>(Family.class);
        final Map<Family, Long> records = new EnumMap<>(Family.class);
        final Map<Family, String> digests = new EnumMap<>(Family.class);
        try (ExecutorService encoders = Executors.newFixedThreadPool(ENCODERS)) {
            for (final Family family : Family.values()) {
                if (family != Family.HEADER) {
                    final @Nullable Path file = directory == null ? null : directory.resolve(family.file());
                    pending.put(family, encoders.submit(() -> encodeTo(family, graph, strings, file, bufferBytes)));
                }
            }
            for (final Map.Entry<Family, Future<Encoded>> family : pending.entrySet()) {
                final Encoded encoded = await(family.getValue(), encoders);
                records.put(family.getKey(), encoded.records());
                digests.put(family.getKey(), encoded.digest());
            }
        }
        return header(graph.header(), records, digests);
    }

    /** A family streamed out: its record count and the sha256 of its bytes. */
    private record Encoded(long records, String digest) {}

    /**
     * Encodes one family through a digest into a new file forced to the disk, or into no file.
     *
     * @param family the family, not the header
     * @param graph the graph
     * @param strings the graph's string table
     * @param file the file to create, or {@code null} to only digest the family
     * @param bufferBytes the bytes gathered before each write
     * @return the family's record count and digest
     * @throws IOException if the file cannot be written
     */
    private static Encoded encodeTo(
            final Family family,
            final SolvedGraph graph,
            final Strings strings,
            final @Nullable Path file,
            final int bufferBytes)
            throws IOException {
        final MessageDigest digest = newSha256();
        if (file == null) {
            return encodeInto(family, graph, strings, digest, OutputStream.nullOutputStream(), bufferBytes);
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            final Encoded encoded =
                    encodeInto(family, graph, strings, digest, Channels.newOutputStream(channel), bufferBytes);
            channel.force(true);
            return encoded;
        }
    }

    private static Encoded encodeInto(
            final Family family,
            final SolvedGraph graph,
            final Strings strings,
            final MessageDigest digest,
            final OutputStream sink,
            final int bufferBytes)
            throws IOException {
        final SolvedFormat.Out out = new SolvedFormat.Out(family, new DigestOutputStream(sink, digest), bufferBytes);
        try {
            final long records = encodeFamily(family, graph, strings, out);
            out.flush();
            return new Encoded(records, HexFormat.of().formatHex(digest.digest()));
        } catch (final UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /**
     * Waits for a family's encoding; on a failure stops the encodings still running and rethrows its cause.
     *
     * @throws IOException if the family's file could not be written, or the wait was interrupted
     */
    private static Encoded await(final Future<Encoded> encoding, final ExecutorService encoders) throws IOException {
        try {
            return encoding.get();
        } catch (final InterruptedException e) {
            encoders.shutdownNow();
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while the solved export was encoded");
        } catch (final ExecutionException e) {
            encoders.shutdownNow();
            final Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("a solved export family failed to encode", cause);
        }
    }

    /**
     * Encodes one family but the header.
     *
     * @return the family's record count, as the header names it
     */
    private static long encodeFamily(
            final Family family, final SolvedGraph graph, final Strings strings, final SolvedFormat.Out out) {
        final SolvedGraph.Program program = graph.program();
        final SolvedGraph.Graph calls = graph.graph();
        return switch (family) {
            case HEADER -> throw new IllegalArgumentException("the header is encoded from the other families");
            case STRINGS -> {
                out.varint(strings.texts.size());
                strings.texts.forEach(out::text);
                yield strings.texts.size();
            }
            case METHODS -> {
                methods(out, program, strings);
                yield program.methodKeys().length;
            }
            case CONTEXTS -> {
                texts(out, calls.contexts(), strings);
                yield calls.contexts().length;
            }
            case NODES -> {
                out.varint(calls.nodeMethods().length);
                for (int node = 0; node < calls.nodeMethods().length; node++) {
                    out.varint(calls.nodeMethods()[node]).varint(calls.nodeContexts()[node]);
                }
                yield calls.nodeMethods().length;
            }
            case EDGES -> {
                edges(out, calls.edges());
                yield calls.edges().edgeFlags().length;
            }
            case PTS -> {
                rows(out, calls.receivers().sets(), true);
                sites(out, calls.receivers().heldResults());
                yield calls.receivers().sets().size();
            }
            case OBJECTS -> {
                objects(out, graph.objects(), strings);
                yield graph.objects().types().length;
            }
            case UNRESOLVED -> {
                sites(out, graph.unresolved());
                yield graph.unresolved().size();
            }
            case SYNTHETIC -> {
                synthetic(out, graph.synthetic(), strings);
                yield graph.synthetic().containers().length;
            }
            case PLUGINS -> {
                plugins(out, graph.plugins(), strings);
                yield pluginRecords(graph.plugins());
            }
            case PHANTOMS -> {
                texts(out, program.phantoms(), strings);
                yield program.phantoms().length;
            }
        };
    }

    /**
     * Decodes the families of an export into a graph, each family in turn from its readers.
     *
     * @param header the export's header
     * @param in the export's family readers, the header read
     * @return the graph
     * @throws IllegalStateException if a family is of another format, truncated or differs from the header
     */
    private static SolvedGraph decode(final SolvedGraph.Header header, final Readers in) {
        final List<String> strings = in.strings();
        final SolvedGraph.Program methods = in.methods(strings);
        final String[] contexts = in.texts(Family.CONTEXTS, strings);
        final SolvedFormat.In nodes = in.open(Family.NODES);
        final int nodeCount = nodes.count();
        final int[] nodeMethods = new int[nodeCount];
        final int[] nodeContexts = new int[nodeCount];
        for (int node = 0; node < nodeCount; node++) {
            nodeMethods[node] = nodes.index();
            nodeContexts[node] = nodes.index();
        }
        in.close(Family.NODES, nodes, nodeCount);
        final SolvedGraph.Edges edges = in.edges(nodeCount);
        final SolvedFormat.In pts = in.open(Family.PTS);
        final SolvedGraph.Rows sets = readRows(pts, true);
        final SolvedGraph.Sites held = readSites(pts);
        in.close(Family.PTS, pts, sets.size());
        final SolvedGraph.Objects objects = in.objects(strings);
        final SolvedFormat.In unresolvedIn = in.open(Family.UNRESOLVED);
        final SolvedGraph.Sites unresolved = readSites(unresolvedIn);
        in.close(Family.UNRESOLVED, unresolvedIn, unresolved.size());
        final SolvedGraph.Synthetic synthetic = in.synthetic(strings);
        final SolvedGraph.Plugins plugins = in.plugins(strings);
        final String[] phantoms = in.texts(Family.PHANTOMS, strings);
        return new SolvedGraph(
                header,
                new SolvedGraph.Program(methods.methodKeys(), methods.methodFlags(), methods.fingerprints(), phantoms),
                new SolvedGraph.Graph(
                        contexts, nodeMethods, nodeContexts, edges, new SolvedGraph.Receivers(sets, held)),
                objects,
                unresolved,
                synthetic,
                plugins);
    }

    private static void methods(final SolvedFormat.Out out, final SolvedGraph.Program program, final Strings strings) {
        final String[] keys = program.methodKeys();
        out.varint(keys.length);
        final int[] fingerprints = program.fingerprints();
        for (int method = 0; method < keys.length; method++) {
            final int base = method * SolvedGraph.FINGERPRINT_WIDTH;
            out.varint(strings.id(keys[method]))
                    .varint(program.methodFlags()[method])
                    .varint(fingerprints[base])
                    .varint(fingerprints[base + 1])
                    .varint(Integer.toUnsignedLong(fingerprints[base + 2]));
        }
    }

    private static void texts(final SolvedFormat.Out out, final String[] texts, final Strings strings) {
        out.varint(texts.length);
        for (final String text : texts) {
            out.varint(strings.id(text));
        }
    }

    private static void edges(final SolvedFormat.Out out, final SolvedGraph.Edges edges) {
        final SolvedGraph.Rows sites = edges.sites();
        final SolvedGraph.Rows callees = edges.callees();
        for (int node = 0; node < sites.size(); node++) {
            out.varint(sites.end(node) - sites.start(node));
            for (int site = sites.start(node); site < sites.end(node); site++) {
                out.varint(sites.value(site)).varint(edges.siteReceivers()[site] + 1L);
                out.varint(callees.end(site) - callees.start(site));
                for (int edge = callees.start(site); edge < callees.end(site); edge++) {
                    final int flags = edges.edgeFlags()[edge];
                    if ((flags & ~FLAG_MASK) != 0) {
                        throw new IllegalArgumentException("edge flags above " + FLAG_BITS + " bits: " + flags);
                    }
                    out.varint(((long) callees.value(edge) << FLAG_BITS) | flags);
                }
            }
        }
    }

    private static void objects(final SolvedFormat.Out out, final SolvedGraph.Objects objects, final Strings strings) {
        final int count = objects.types().length;
        out.varint(count);
        for (int object = 0; object < count; object++) {
            final String descriptor = objects.descriptors()[object];
            out.varint(strings.id(objects.types()[object]))
                    .varint(objects.kinds()[object])
                    .varint(descriptor.isEmpty() ? 0 : strings.id(descriptor) + 1L)
                    .varint(objects.containers()[object] + 1L)
                    .varint(objects.flags()[object]);
            row(out, objects.parts(), object, false);
            out.varint(objects.allocations().method(object) + 1L)
                    .varint(objects.allocations().ref(object));
        }
    }

    private static void synthetic(
            final SolvedFormat.Out out, final SolvedGraph.Synthetic synthetic, final Strings strings) {
        out.varint(synthetic.varTypes().length);
        for (final String type : synthetic.varTypes()) {
            out.varint(strings.id(type));
        }
        final int count = synthetic.containers().length;
        out.varint(count);
        for (int call = 0; call < count; call++) {
            out.varint(synthetic.containers()[call])
                    .varint(synthetic.kinds()[call])
                    .varint(strings.id(synthetic.methodRefs()[call]))
                    .varint(synthetic.lines()[call] + 1L);
            final SolvedGraph.Rows vars = synthetic.vars();
            out.varint(vars.end(call) - vars.start(call));
            for (int var = vars.start(call); var < vars.end(call); var++) {
                out.varint(vars.value(var) + 1L);
            }
            out.varint(synthetic.origins().method(call) + 1L)
                    .varint(synthetic.origins().ref(call));
        }
    }

    private static void plugins(final SolvedFormat.Out out, final SolvedGraph.Plugins plugins, final Strings strings) {
        sites(out, plugins.modelled());
        sites(out, plugins.refused());
        for (final String refusal : plugins.refusals()) {
            out.varint(strings.id(refusal));
        }
        sites(out, plugins.unresolvedHandles());
        sites(out, plugins.unknownClasses());
        sites(out, plugins.registering());
        rows(out, plugins.callbacks(), false);
        sites(out, plugins.dropped());
        sites(out, plugins.falseInstanceOf());
    }

    private static long pluginRecords(final SolvedGraph.Plugins plugins) {
        return (long) plugins.modelled().size()
                + plugins.refused().size()
                + plugins.unresolvedHandles().size()
                + plugins.unknownClasses().size()
                + plugins.registering().size()
                + plugins.dropped().size()
                + plugins.falseInstanceOf().size();
    }

    private static byte[] header(
            final SolvedGraph.Header header, final Map<Family, Long> records, final Map<Family, String> digests) {
        final SolvedFormat.Out out = new SolvedFormat.Out(Family.HEADER).varint(SolvedFormat.FORMAT);
        out.varint(header.key().size());
        header.key().forEach(out::text);
        out.varint(header.contextSensitive() ? 1 : 0).varint(header.reachedMethods());
        out.varint(Family.values().length - 1L);
        for (final Family family : Family.values()) {
            if (family != Family.HEADER) {
                out.text(family.file()).varint(records.getOrDefault(family, 0L)).text(required(digests, family));
            }
        }
        return out.toByteArray();
    }

    /** Writes a list of sites: its size, then per site its method id plus one and its reference. */
    private static void sites(final SolvedFormat.Out out, final SolvedGraph.Sites sites) {
        out.varint(sites.size());
        for (int entry = 0; entry < sites.size(); entry++) {
            out.varint(sites.method(entry) + 1L).varint(sites.ref(entry));
        }
    }

    private static SolvedGraph.Sites readSites(final SolvedFormat.In in) {
        final int count = in.count();
        final int[] pairs = new int[2 * count];
        for (int entry = 0; entry < count; entry++) {
            pairs[2 * entry] = in.index() - 1;
            pairs[2 * entry + 1] = in.index();
        }
        return new SolvedGraph.Sites(pairs);
    }

    /** Writes rows: their count, then each row. */
    private static void rows(final SolvedFormat.Out out, final SolvedGraph.Rows rows, final boolean deltas) {
        out.varint(rows.size());
        for (int row = 0; row < rows.size(); row++) {
            row(out, rows, row, deltas);
        }
    }

    /** Writes one row: its length, then its values, as differences to the previous value when sorted ascending. */
    private static void row(
            final SolvedFormat.Out out, final SolvedGraph.Rows rows, final int row, final boolean deltas) {
        out.varint(rows.end(row) - rows.start(row));
        int previous = 0;
        for (int index = rows.start(row); index < rows.end(row); index++) {
            final int value = rows.value(index);
            out.varint(deltas ? value - previous : value);
            previous = value;
        }
    }

    private static SolvedGraph.Rows readRows(final SolvedFormat.In in, final boolean deltas) {
        final int count = in.count();
        final int[] starts = new int[count + 1];
        final IntList values = new IntList();
        for (int row = 0; row < count; row++) {
            readRow(in, values, deltas);
            starts[row + 1] = values.size;
        }
        return new SolvedGraph.Rows(starts, values.toArray());
    }

    private static void readRow(final SolvedFormat.In in, final IntList values, final boolean deltas) {
        final int length = in.count();
        int previous = 0;
        for (int index = 0; index < length; index++) {
            final int value = deltas ? Math.addExact(previous, in.index()) : in.index();
            values.add(value);
            previous = value;
        }
    }

    private static String required(final Map<Family, String> digests, final Family family) {
        final String digest = digests.get(family);
        if (digest == null) {
            throw new IllegalStateException("the solved export has no digest of " + family.file());
        }
        return digest;
    }

    /** The sha256 of bytes, in lower-case hex. */
    static String sha256(final byte[] bytes) {
        return HexFormat.of().formatHex(newSha256().digest(bytes));
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java runtime has SHA-256", e);
        }
    }

    private static void writeForced(final Path file, final byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    /** Deletes a directory of plain files, if it exists. */
    static void deleteFlat(final Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> files = Files.list(directory)) {
            for (final Path file : files.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(directory);
    }

    /** The sorted string table of a graph. */
    private static final class Strings {

        private final List<String> texts;
        private final Map<String, Integer> ids = new HashMap<>();

        private Strings(final List<String> texts) {
            this.texts = texts;
            for (int id = 0; id < texts.size(); id++) {
                this.ids.put(texts.get(id), id);
            }
        }

        static Strings of(final SolvedGraph graph) {
            final SortedSet<String> texts = new TreeSet<>(CallGraphText.BYTE_ORDER);
            texts.addAll(Arrays.asList(graph.program().methodKeys()));
            texts.addAll(Arrays.asList(graph.program().phantoms()));
            texts.addAll(Arrays.asList(graph.graph().contexts()));
            texts.addAll(Arrays.asList(graph.objects().types()));
            for (final String descriptor : graph.objects().descriptors()) {
                if (!descriptor.isEmpty()) {
                    texts.add(descriptor);
                }
            }
            texts.addAll(Arrays.asList(graph.synthetic().varTypes()));
            texts.addAll(Arrays.asList(graph.synthetic().methodRefs()));
            texts.addAll(graph.plugins().refusals());
            return new Strings(List.copyOf(texts));
        }

        int id(final String text) {
            final Integer id = this.ids.get(text);
            if (id == null) {
                throw new IllegalStateException("a text outside the string table: " + text);
            }
            return id;
        }
    }

    /**
     * The family readers of one export: {@link #requireDigests} checks every family's digest in a pass of its own
     * before any decoding; then one family at a time streams from its file and is checked for its end and the header's
     * record count when closed.
     */
    private static final class Readers {

        private final Path directory;
        private final int bufferBytes;
        private final Map<Family, Long> records = new EnumMap<>(Family.class);
        private final Map<Family, String> digests = new EnumMap<>(Family.class);
        private @Nullable Opened current;

        Readers(final Path directory, final int bufferBytes) {
            this.directory = directory;
            this.bufferBytes = bufferBytes;
        }

        /** The open family and its stream. */
        private record Opened(Family family, InputStream stream) {}

        /**
         * Reads the header family: the format, the key and per other family its record count and digest.
         *
         * @param bytes the header file's bytes
         * @return the header
         */
        SolvedGraph.Header header(final byte[] bytes) {
            final SolvedFormat.In header = new SolvedFormat.In(Family.HEADER, bytes);
            final int format = header.index();
            if (format != SolvedFormat.FORMAT) {
                throw new IllegalStateException("solved export format " + format + ", expected " + SolvedFormat.FORMAT);
            }
            final int keyLines = header.count();
            final List<String> key = new ArrayList<>(keyLines);
            for (int line = 0; line < keyLines; line++) {
                key.add(header.text());
            }
            final boolean contextSensitive = header.index() != 0;
            final int reached = header.index();
            final int families = header.index();
            if (families != Family.values().length - 1) {
                throw new IllegalStateException("the header names " + families + " families");
            }
            for (final Family family : Family.values()) {
                if (family == Family.HEADER) {
                    continue;
                }
                final String name = header.text();
                if (!name.equals(family.file())) {
                    throw new IllegalStateException(
                            "the header names the family " + name + " where " + family.file() + " belongs");
                }
                this.records.put(family, header.varint());
                this.digests.put(family, header.text());
            }
            header.end();
            return new SolvedGraph.Header(key, contextSensitive, reached);
        }

        SolvedFormat.In open(final Family family) {
            if (this.current != null) {
                throw new IllegalStateException("the solved export family "
                        + this.current.family().file() + " is still open where " + family.file() + " opens");
            }
            final FileChannel channel;
            try {
                channel = FileChannel.open(this.directory.resolve(family.file()), StandardOpenOption.READ);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            final InputStream stream = Channels.newInputStream(channel);
            this.current = new Opened(family, stream);
            final long size;
            try {
                size = channel.size();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            return new SolvedFormat.In(family, stream, size, this.bufferBytes);
        }

        void close(final Family family, final SolvedFormat.In in, final long count) {
            in.end();
            final Opened opened = this.current;
            if (opened == null || opened.family() != family) {
                throw new IllegalStateException("the solved export family " + family.file() + " is not open");
            }
            this.current = null;
            try {
                opened.stream().close();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            final Long expected = this.records.get(family);
            if (expected == null || expected != count) {
                throw new IllegalStateException("the solved export family " + family.file() + " holds " + count
                        + " records, the header names " + expected);
            }
        }

        /**
         * Streams every family but the header through its digest alone, a fixed buffer at a time, and compares each
         * with the header's digest.
         *
         * @throws IOException if a family cannot be read
         * @throws IllegalStateException if a family is missing or differs from its digest in the header
         */
        void requireDigests() throws IOException {
            for (final Family family : Family.values()) {
                if (family == Family.HEADER) {
                    continue;
                }
                final MessageDigest digest = newSha256();
                try (InputStream stream =
                        new DigestInputStream(Files.newInputStream(this.directory.resolve(family.file())), digest)) {
                    stream.transferTo(OutputStream.nullOutputStream());
                } catch (final NoSuchFileException e) {
                    throw new IllegalStateException(
                            "the solved export " + this.directory + " has no family " + family.file(), e);
                }
                if (!HexFormat.of().formatHex(digest.digest()).equals(this.digests.get(family))) {
                    throw new IllegalStateException(
                            "the solved export family " + family.file() + " differs from its digest in the header");
                }
            }
        }

        /**
         * Checks that the decoding closed every family it opened.
         *
         * @throws IllegalStateException if a family is still open
         */
        void requireClosed() {
            final Opened opened = this.current;
            if (opened != null) {
                throw new IllegalStateException(
                        "the solved export family " + opened.family().file() + " was decoded without being closed");
            }
        }

        /**
         * Closes the family left open by a failed read, if any; a failure to close is added to the read's failure.
         *
         * @param failure the read's failure
         */
        void release(final Throwable failure) {
            final Opened opened = this.current;
            this.current = null;
            if (opened != null) {
                try {
                    opened.stream().close();
                } catch (final IOException e) {
                    failure.addSuppressed(e);
                }
            }
        }

        List<String> strings() {
            final SolvedFormat.In in = this.open(Family.STRINGS);
            final int count = in.count();
            final List<String> texts = new ArrayList<>(count);
            for (int id = 0; id < count; id++) {
                texts.add(in.text());
            }
            this.close(Family.STRINGS, in, count);
            return texts;
        }

        String[] texts(final Family family, final List<String> strings) {
            final SolvedFormat.In in = this.open(family);
            final String[] texts = new String[in.count()];
            for (int index = 0; index < texts.length; index++) {
                texts[index] = text(strings, in.index());
            }
            this.close(family, in, texts.length);
            return texts;
        }

        SolvedGraph.Program methods(final List<String> strings) {
            final SolvedFormat.In in = this.open(Family.METHODS);
            final int count = in.count();
            final String[] keys = new String[count];
            final int[] flags = new int[count];
            final int[] fingerprints = new int[count * SolvedGraph.FINGERPRINT_WIDTH];
            for (int method = 0; method < count; method++) {
                final int base = method * SolvedGraph.FINGERPRINT_WIDTH;
                keys[method] = text(strings, in.index());
                flags[method] = in.index();
                fingerprints[base] = in.index();
                fingerprints[base + 1] = in.index();
                final long crc = in.varint();
                if (crc > 0xFFFF_FFFFL) {
                    throw new IllegalStateException("a crc32 above 32 bits in " + Family.METHODS.file());
                }
                fingerprints[base + 2] = (int) crc;
            }
            this.close(Family.METHODS, in, count);
            return new SolvedGraph.Program(keys, flags, fingerprints, new String[0]);
        }

        SolvedGraph.Edges edges(final int nodeCount) {
            final SolvedFormat.In in = this.open(Family.EDGES);
            final int[] siteStarts = new int[nodeCount + 1];
            final IntList siteRefs = new IntList();
            final IntList receivers = new IntList();
            final IntList calleeStarts = new IntList();
            final IntList callees = new IntList();
            final IntList flags = new IntList();
            calleeStarts.add(0);
            for (int node = 0; node < nodeCount; node++) {
                final int sites = in.count();
                for (int site = 0; site < sites; site++) {
                    siteRefs.add(in.index());
                    receivers.add(in.index() - 1);
                    final int edges = in.count();
                    for (int edge = 0; edge < edges; edge++) {
                        final long record = in.varint();
                        final long callee = record >>> FLAG_BITS;
                        if (callee >= nodeCount) {
                            throw new IllegalStateException("an edge to node " + callee + " of " + nodeCount);
                        }
                        callees.add((int) callee);
                        flags.add((int) (record & FLAG_MASK));
                    }
                    calleeStarts.add(callees.size);
                }
                siteStarts[node + 1] = siteRefs.size;
            }
            this.close(Family.EDGES, in, flags.size);
            return new SolvedGraph.Edges(
                    new SolvedGraph.Rows(siteStarts, siteRefs.toArray()),
                    receivers.toArray(),
                    new SolvedGraph.Rows(calleeStarts.toArray(), callees.toArray()),
                    flags.toArray());
        }

        SolvedGraph.Objects objects(final List<String> strings) {
            final SolvedFormat.In in = this.open(Family.OBJECTS);
            final int count = in.count();
            final String[] types = new String[count];
            final int[] kinds = new int[count];
            final String[] descriptors = new String[count];
            final int[] containers = new int[count];
            final int[] flags = new int[count];
            final int[] partStarts = new int[count + 1];
            final IntList parts = new IntList();
            final int[] allocations = new int[2 * count];
            for (int object = 0; object < count; object++) {
                types[object] = text(strings, in.index());
                kinds[object] = in.index();
                final int descriptor = in.index();
                descriptors[object] = descriptor == 0 ? "" : text(strings, descriptor - 1);
                containers[object] = in.index() - 1;
                flags[object] = in.index();
                readRow(in, parts, false);
                partStarts[object + 1] = parts.size;
                allocations[2 * object] = in.index() - 1;
                allocations[2 * object + 1] = in.index();
            }
            this.close(Family.OBJECTS, in, count);
            return new SolvedGraph.Objects(
                    types,
                    kinds,
                    descriptors,
                    containers,
                    flags,
                    new SolvedGraph.Rows(partStarts, parts.toArray()),
                    new SolvedGraph.Sites(allocations));
        }

        SolvedGraph.Synthetic synthetic(final List<String> strings) {
            final SolvedFormat.In in = this.open(Family.SYNTHETIC);
            final String[] varTypes = new String[in.count()];
            for (int var = 0; var < varTypes.length; var++) {
                varTypes[var] = text(strings, in.index());
            }
            final int count = in.count();
            final int[] containers = new int[count];
            final int[] kinds = new int[count];
            final String[] methodRefs = new String[count];
            final int[] lines = new int[count];
            final int[] varStarts = new int[count + 1];
            final IntList vars = new IntList();
            final int[] origins = new int[2 * count];
            for (int call = 0; call < count; call++) {
                containers[call] = in.index();
                kinds[call] = in.index();
                methodRefs[call] = text(strings, in.index());
                lines[call] = in.index() - 1;
                final int refs = in.count();
                for (int var = 0; var < refs; var++) {
                    vars.add(in.index() - 1);
                }
                varStarts[call + 1] = vars.size;
                origins[2 * call] = in.index() - 1;
                origins[2 * call + 1] = in.index();
            }
            this.close(Family.SYNTHETIC, in, count);
            return new SolvedGraph.Synthetic(
                    varTypes,
                    containers,
                    kinds,
                    methodRefs,
                    lines,
                    new SolvedGraph.Rows(varStarts, vars.toArray()),
                    new SolvedGraph.Sites(origins));
        }

        SolvedGraph.Plugins plugins(final List<String> strings) {
            final SolvedFormat.In in = this.open(Family.PLUGINS);
            final SolvedGraph.Sites modelled = readSites(in);
            final SolvedGraph.Sites refused = readSites(in);
            final List<String> refusals = new ArrayList<>(refused.size());
            for (int entry = 0; entry < refused.size(); entry++) {
                refusals.add(text(strings, in.index()));
            }
            final SolvedGraph.Sites handles = readSites(in);
            final SolvedGraph.Sites unknownClasses = readSites(in);
            final SolvedGraph.Sites registering = readSites(in);
            final SolvedGraph.Rows callbacks = readRows(in, false);
            if (callbacks.size() != registering.size()) {
                throw new IllegalStateException(
                        "callbacks for " + callbacks.size() + " of " + registering.size() + " registering calls");
            }
            final SolvedGraph.Sites dropped = readSites(in);
            final SolvedGraph.Sites falseInstanceOf = readSites(in);
            final SolvedGraph.Plugins plugins = new SolvedGraph.Plugins(
                    modelled,
                    refused,
                    refusals,
                    handles,
                    unknownClasses,
                    registering,
                    callbacks,
                    dropped,
                    falseInstanceOf);
            this.close(Family.PLUGINS, in, pluginRecords(plugins));
            return plugins;
        }

        private static String text(final List<String> strings, final int id) {
            if (id >= strings.size()) {
                throw new IllegalStateException("a string id " + id + " outside the table of " + strings.size());
            }
            return strings.get(id);
        }
    }

    /** A growing int array. */
    private static final class IntList {

        private int[] values = new int[16];
        private int size;

        void add(final int value) {
            if (this.size == this.values.length) {
                this.values = Arrays.copyOf(this.values, this.size * 2);
            }
            this.values[this.size++] = value;
        }

        int[] toArray() {
            return Arrays.copyOf(this.values, this.size);
        }
    }
}
