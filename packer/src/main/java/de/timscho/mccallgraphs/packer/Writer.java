package de.timscho.mccallgraphs.packer;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Writes the files of a stored graph as numbers. */
final class Writer {
    /** How the row begins that names the method of the rows behind it. */
    private static final String METHOD_ROW = "M ";

    private final Path packed;
    private final PublishedFolder target;
    private final Path work;
    private final RowNumbers numbers;
    private final Digests digests;
    private final String level;

    Writer(
            final Path packed,
            final Path target,
            final Path work,
            final RowNumbers numbers,
            final Digests digests,
            final String level) {
        this.packed = packed;
        this.target = new PublishedFolder(target);
        this.work = work;
        this.numbers = numbers;
        this.digests = digests;
        this.level = level;
    }

    List<FileFact> write(final BodyStep bodies, final JarNames names) throws IOException, PackException {
        final StoredFolder stored = new StoredFolder(this.packed);
        final StoredFolder.Listed listed = stored.listed();
        final List<FileFact> contents = new ArrayList<>();
        for (final String name : listed.files()) {
            try (InputStream in = stored.open(name)) {
                contents.add(PublishedFolder.isMade(name) ? Checked.of(in, name) : this.file(name, in));
            }
        }
        final KeyParts key = KeyParts.of(stored.key());
        try (InputStream in =
                new ByteArrayInputStream(StoredFolder.rows(key.settings()).getBytes(StandardCharsets.UTF_8))) {
            this.file(PublishedFolder.SETTINGS, in);
        }
        final Path rest = this.work.resolve(PublishedFolder.REST);
        bodies.writeRest(this.packed, rest);
        requireNoPinnedBody(rest, names);
        this.numbers.body(true);
        try (InputStream in = Files.newInputStream(rest)) {
            this.file(PublishedFolder.REST, in);
        }
        this.requireNothingLeftOver();
        this.target.writeLists(new PublishedFolder.Contents(contents, listed.leftOut()), key.inputs(), this.digests);
        return this.target.facts();
    }

    /**
     * The rest is for the bodies that the solver made itself. One that a class file holds, be it of the game, a library
     * or Java, is made again from that file and never published, not as numbers either.
     */
    private static void requireNoPinnedBody(final Path rest, final JarNames names) throws IOException, PackException {
        final Set<String> given = new HashSet<>();
        try (Stream<String> rows = Files.lines(rest, StandardCharsets.ISO_8859_1)) {
            rows.filter(row -> row.startsWith(METHOD_ROW)).forEach(row -> given.add(row.split(" ", 3)[1]));
        }
        final long pinned = names.withCode().stream()
                .filter(place -> given.contains(names.methods().get(place)))
                .count();
        if (pinned > 0) {
            throw new PackException(
                    PackException.Code.PINNED_BODY,
                    pinned + " of " + given.size() + " method bodies of the rest stand in a pinned file");
        }
    }

    /** Writes the flows of the run that the graph is of, with the inputs of the graph. */
    List<FileFact> writeFlows(final StoredFolder graph) throws IOException, PackException {
        final StoredFolder stored = new StoredFolder(this.packed);
        final List<String> names = stored.flows();
        if (names.isEmpty()) {
            throw new PackException(PackException.Code.MISSING_FILE, "the folder holds no flows");
        }
        requireSameRun(graph, stored, names);
        final List<FileFact> contents = new ArrayList<>();
        for (final String name : names) {
            try (InputStream in = stored.open(name)) {
                contents.add(this.file(name, in));
            }
        }
        this.requireNothingLeftOver();
        this.target.writeLists(
                new PublishedFolder.Contents(contents, List.of()),
                KeyParts.of(graph.key()).inputs(),
                this.digests);
        return this.target.facts();
    }

    /** Refuses flows of another run than that of the graph. */
    static void requireSameRun(final StoredFolder graph, final StoredFolder flows, final List<String> names)
            throws IOException, PackException {
        if (!flows.run(names).equals(graph.run(List.of("starts.txt")))) {
            throw new PackException(PackException.Code.CONTENT_DIFFERS, "the flows are of another run than the graph");
        }
    }

    /** Writes one file; gives the size and checksum of the content it was made from. */
    private FileFact file(final String name, final InputStream in) throws IOException, PackException {
        try (Checked sum = new Checked(OutputStream.nullOutputStream());
                OutputStream out = Xz.pack(this.target.path(name), this.level)) {
            NumbersForm.copy(
                    name, new Seen(in, sum), out, NumberForm.STORED, NumberForm.PUBLISHED, this.numbers::write);
            return sum.fact(name);
        }
    }

    private void requireNothingLeftOver() throws IOException, PackException {
        final Map<String, Integer> leftovers = new TreeMap<>(this.numbers.leftovers());
        if (leftovers.isEmpty()) {
            return;
        }
        final List<String> rows = new ArrayList<>();
        leftovers.forEach((word, times) -> rows.add(times + "\t" + word));
        Files.writeString(this.work.resolve("leftovers.tsv"), StoredFolder.rows(rows), StandardCharsets.ISO_8859_1);
        throw new PackException(
                PackException.Code.TEXT_LEFT_OVER,
                leftovers.size() + " words or texts have no number and are not ours");
    }

    /** Hands on what is read and lets it pass through a sum as well. */
    private static final class Seen extends FilterInputStream {
        private final Checked sum;

        private Seen(final InputStream in, final Checked sum) {
            super(in);
            this.sum = sum;
        }

        @Override
        public int read() throws IOException {
            final int one = super.read();
            if (one >= 0) {
                this.sum.write(one);
            }
            return one;
        }

        @Override
        public int read(final byte[] data, final int from, final int size) throws IOException {
            final int count = super.read(data, from, size);
            if (count > 0) {
                this.sum.write(data, from, count);
            }
            return count;
        }
    }
}
