package de.timscho.mccallgraphs.packer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A graph as it is published: its files with numbers, packed by xz, and three small readable lists. The list of contents
 * says what the rebuilt files must be.
 */
final class PublishedFolder {
    static final String SETTINGS = "settings.txt";
    static final String REST = "rest.txt";

    private static final String CONTENTS = "contents.tsv";
    private static final String DIGESTS = "digests.txt";
    private static final String INPUTS = "inputs.tsv";
    private static final String FORMAT = "format\t" + NumbersForm.FORMAT;
    private static final Pattern BODY = Pattern.compile("(code|unreached)(-[0-9]+)?\\.txt");
    private static final Pattern FILE = Pattern.compile("[a-z]+(-[a-z0-9]+)?\\.(txt|bin)\t[0-9]{1,18}\t[0-9a-f]{64}");

    private final Path folder;

    PublishedFolder(final Path folder) {
        this.folder = folder;
    }

    /** What the stored files are, and the rows of those that were left out. */
    record Contents(List<FileFact> files, List<String> leftOut) {}

    Path path(final String name) {
        return this.folder.resolve(name + ".xz");
    }

    /** Whether a stored file of this name is not converted but made from others. */
    static boolean isMade(final String name) {
        return name.equals(StoredFolder.KEY) || BODY.matcher(name).matches();
    }

    /** Whether a file is one of numbers; {@link NumberFile} knows the kinds there are. */
    static boolean isBinary(final String name) {
        return name.endsWith(".bin");
    }

    void writeLists(final Contents contents, final List<String> inputs, final Digests digests) throws IOException {
        final List<String> rows = new ArrayList<>();
        rows.add(FORMAT);
        contents.files.forEach(fact -> rows.add(fact.file() + "\t" + fact.bytes() + "\t" + fact.sha256()));
        rows.addAll(contents.leftOut);
        Files.writeString(this.folder.resolve(CONTENTS), StoredFolder.rows(rows));
        Files.writeString(this.folder.resolve(INPUTS), StoredFolder.rows(inputs));
        Files.writeString(this.folder.resolve(DIGESTS), StoredFolder.rows(digests.all()));
    }

    Contents contents() throws IOException, PackException {
        final List<String> rows = this.readable(CONTENTS);
        if (rows.isEmpty() || !rows.getFirst().equals(FORMAT)) {
            throw new PackException(
                    PackException.Code.UNKNOWN_FORM, "this version reads the format " + NumbersForm.FORMAT + " only");
        }
        final List<FileFact> files = new ArrayList<>();
        final List<String> leftOut = new ArrayList<>();
        for (final String row : rows.subList(1, rows.size())) {
            if (FILE.matcher(row).matches()) {
                final String[] columns = row.split("\t", -1);
                files.add(new FileFact(columns[0], Long.parseLong(columns[1]), columns[2]));
            } else if (row.contains("\tleft out\t")) {
                leftOut.add(row);
            } else {
                throw new PackException(PackException.Code.UNKNOWN_FORM, "a row of the list of contents");
            }
        }
        return new Contents(files, leftOut);
    }

    /** The checksum of the list of contents, which fixes the form and every stored file. */
    String checksum() throws IOException, PackException {
        this.contents();
        return Checked.ofFile(this.folder.resolve(CONTENTS), CONTENTS).sha256();
    }

    List<String> inputs() throws IOException, PackException {
        return this.readable(INPUTS);
    }

    Digests digests() throws IOException, PackException {
        return new Digests(this.readable(DIGESTS));
    }

    private List<String> readable(final String name) throws IOException, PackException {
        if (!Files.isRegularFile(this.folder.resolve(name))) {
            throw new PackException(PackException.Code.MISSING_FILE, "the published folder has no " + name);
        }
        return Files.readAllLines(this.folder.resolve(name));
    }

    /** All files that lie in the folder, sorted by name. */
    List<FileFact> facts() throws IOException {
        final List<Path> paths;
        try (Stream<Path> all = Files.list(this.folder)) {
            paths = all.sorted().toList();
        }
        final List<FileFact> facts = new ArrayList<>();
        for (final Path path : paths) {
            facts.add(Checked.ofFile(path, String.valueOf(path.getFileName())));
        }
        return facts;
    }
}
