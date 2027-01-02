package de.timscho.mccallgraphs.rules;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** A small result written by hand, in the form the solver writes. What a test does not name is empty. */
final class PlantedResult {
    static final String RUN = "ab".repeat(32);

    private final Path folder;
    private final Map<String, List<String>> texts = new TreeMap<>();
    private final List<String> code = new ArrayList<>();
    private final List<Edge> edges = new ArrayList<>();
    private final Map<Place, int[]> variables = new LinkedHashMap<>();
    private final List<int[]> sets = new ArrayList<>();
    private final List<int[]> heap = new ArrayList<>();

    /** A call the solver has found. */
    private record Edge(String caller, int statement, String callee, String kind) {}

    PlantedResult(final Path folder) {
        this.folder = folder;
        for (final String name :
                List.of("classes", "fields", "objects", "methods", "open", "starts", "decided", "flows")) {
            this.texts.put(name, new ArrayList<>());
        }
    }

    Path folder() {
        return this.folder;
    }

    /** Adds rows to one of the files of text. */
    PlantedResult rows(final String file, final String... rows) {
        Objects.requireNonNull(this.texts.get(file)).addAll(List.of(rows));
        return this;
    }

    /** Adds a class with everything directly above it, the class first. */
    PlantedResult type(final String name, final String kind, final String above, final String... interfaces) {
        return this.rows("classes", String.join("\t", name, above, kind, "-", "-", String.join(",", interfaces), "17"));
    }

    /** Adds a method that is reached, with its body. */
    PlantedResult method(final String key, final String head, final String... statements) {
        this.rows("methods", key + "\treached\t1");
        this.code.add("M " + key + " " + head);
        this.code.addAll(List.of(statements));
        return this;
    }

    PlantedResult call(final String caller, final int statement, final String kind, final String... callees) {
        for (final String callee : callees) {
            this.edges.add(new Edge(caller, statement, callee, kind));
        }
        return this;
    }

    /** Says what a variable holds: a new set of these objects, each named by its place. */
    PlantedResult holds(final String method, final int variable, final int... objects) {
        this.variables.put(new Place(method, variable), objects);
        return this;
    }

    /** Says what a field of an object holds, or with -1 for the field, what an array holds. */
    PlantedResult heap(final int field, final int object, final int... held) {
        this.heap.add(new int[] {field, object, this.sets.size()});
        this.sets.add(held);
        return this;
    }

    /** Changes the one statement that has this text. */
    PlantedResult change(final String old, final String changed) {
        final List<String> found =
                this.code.stream().filter(row -> row.contains(old)).toList();
        if (found.size() != 1) {
            throw new IllegalArgumentException(found.size() + " statements have " + old);
        }
        this.code.replaceAll(row -> row.replace(old, changed));
        return this;
    }

    RawResult write() throws IOException {
        Files.createDirectories(this.folder);
        for (final Map.Entry<String, List<String>> one : this.texts.entrySet()) {
            final List<String> rows = new ArrayList<>(one.getValue());
            rows.add("# end " + rows.size());
            this.text(one.getKey(), rows);
        }
        final List<String> rows = new ArrayList<>(this.code);
        final long methods = rows.stream().filter(row -> row.startsWith("M ")).count();
        final long handlers = rows.stream().filter(row -> row.startsWith("H ")).count();
        rows.add("# end " + methods + " " + (rows.size() - methods - handlers) + " last");
        this.text("code", rows);
        this.binary("calls", this.calls());
        final int[] held = this.variables.values().stream()
                .mapToInt(objects -> {
                    this.sets.add(objects);
                    return this.sets.size() - 1;
                })
                .toArray();
        this.binary("variables", this.variables(held));
        final ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (final int[] set : this.sets) {
            number(all, set.length);
            int last = 0;
            for (final int object : Arrays.stream(set).sorted().toArray()) {
                number(all, object - last);
                last = object;
            }
        }
        this.binary("sets", all.toByteArray());
        this.binary("heap", this.heapContent());
        return new RawResult(this.folder);
    }

    void text(final String name, final List<String> rows) throws IOException {
        try (OutputStream out = this.create(name + ".txt.gz")) {
            out.write(("# raw 3 " + name + " " + RUN + "\n" + String.join("\n", rows) + "\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    private void binary(final String name, final byte[] content) throws IOException {
        try (OutputStream out = this.create(name + ".bin.gz")) {
            out.write(("# raw 3 " + name + " " + RUN + "\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(content);
            out.write(("# end " + content.length + "\n").getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    private OutputStream create(final String file) throws IOException {
        return new GZIPOutputStream(Files.newOutputStream(this.folder.resolve(file)));
    }

    private byte[] calls() throws IOException {
        final List<String> keys = new ArrayList<>();
        Objects.requireNonNull(this.texts.get("methods")).forEach(row -> keys.add(row.split("\t", 2)[0]));
        final int listed = keys.size();
        final List<String> kinds = new ArrayList<>();
        final Map<Integer, Map<Integer, List<Edge>>> callers = new TreeMap<>();
        for (final Edge edge : this.edges) {
            List.of(edge.caller, edge.callee).stream()
                    .filter(one -> !keys.contains(one))
                    .forEach(keys::add);
            if (!kinds.contains(edge.kind)) {
                kinds.add(edge.kind);
            }
            callers.computeIfAbsent(keys.indexOf(edge.caller), _ -> new TreeMap<>())
                    .computeIfAbsent(edge.statement, _ -> new ArrayList<>())
                    .add(edge);
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        number(out, listed);
        texts(out, keys.subList(listed, keys.size()));
        texts(out, kinds);
        number(out, callers.size());
        int set = 0;
        for (final Map.Entry<Integer, Map<Integer, List<Edge>>> caller : callers.entrySet()) {
            number(out, caller.getKey());
            number(out, 1);
            number(out, 0);
            number(out, caller.getValue().size());
            for (final Map.Entry<Integer, List<Edge>> call : caller.getValue().entrySet()) {
                number(out, call.getKey() + 1);
                number(out, set);
                set++;
                number(out, call.getValue().size());
                int last = 0;
                for (final Edge edge : call.getValue().stream()
                        .sorted((one, other) -> Integer.compare(keys.indexOf(one.callee), keys.indexOf(other.callee)))
                        .toList()) {
                    number(out, keys.indexOf(edge.callee) - last);
                    last = keys.indexOf(edge.callee);
                    number(out, 0);
                    number(out, kinds.indexOf(edge.kind));
                }
            }
        }
        return out.toByteArray();
    }

    private byte[] variables(final int[] held) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        number(out, this.variables.size());
        int next = 0;
        for (final Place place : this.variables.keySet()) {
            texts(out, List.of(place.method()), false);
            number(out, 1);
            number(out, place.variable() + 1);
            number(out, 1);
            number(out, 0);
            number(out, held[next]);
            next++;
        }
        return out.toByteArray();
    }

    private byte[] heapContent() {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final List<int[]> ofFields =
                this.heap.stream().filter(one -> one[0] >= 0).toList();
        number(out, ofFields.size());
        ofFields.forEach(one -> Arrays.stream(one).forEach(value -> number(out, value)));
        number(out, 0);
        number(out, this.heap.size() - ofFields.size());
        this.heap.stream().filter(one -> one[0] < 0).forEach(one -> {
            number(out, one[1]);
            number(out, one[2]);
        });
        return out.toByteArray();
    }

    private static void texts(final ByteArrayOutputStream out, final List<String> texts) throws IOException {
        texts(out, texts, true);
    }

    private static void texts(final ByteArrayOutputStream out, final List<String> texts, final boolean isCounted)
            throws IOException {
        if (isCounted) {
            number(out, texts.size());
        }
        for (final String text : texts) {
            number(out, text.length());
            out.write(text.getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    private static void number(final ByteArrayOutputStream out, final int value) {
        int left = value;
        while (left > 127) {
            out.write((left & 127) | 128);
            left >>>= 7;
        }
        out.write(left);
    }

    /** The files of the small program: a jar with the sample classes, and the Java that runs the tests. */
    static ProgramFiles files(final Path folder, final String... classes) throws IOException {
        final Path jar = folder.resolve("program.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (final String name : classes) {
                out.putNextEntry(new ZipEntry(name + ".class"));
                try (InputStream in = Objects.requireNonNull(
                        PlantedResult.class.getClassLoader().getResourceAsStream(name + ".class"))) {
                    in.transferTo(out);
                }
            }
        }
        return new ProgramFiles(jar, List.of(), Path.of(System.getProperty("java.home")));
    }

    /** The sources of this module. */
    static Path sources() throws URISyntaxException {
        Path module = Path.of(PlantedResult.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        while (!Files.isDirectory(module.resolve("src"))) {
            module = Objects.requireNonNull(module.getParent());
        }
        return module.resolve("src").resolve("main").resolve("java");
    }
}
