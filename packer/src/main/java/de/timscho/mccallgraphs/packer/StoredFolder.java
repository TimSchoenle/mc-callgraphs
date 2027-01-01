package de.timscho.mccallgraphs.packer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A graph in the form the reader opens: its files, the key, and a list of them all with their checksums. The list says of
 * each file how it lies there: {@code calls.bin} plain, {@code calls.bin.gz} packed.
 */
final class StoredFolder {
    static final String KEY = "key.txt";

    private static final String LIST = "facts.txt";
    private static final String ENDING = ".gz";
    private static final String LEFT_OUT = "\tleft out\t";
    private static final Pattern FLOWS = Pattern.compile("flows(-[0-9]+)?\\.txt");
    private static final Pattern HEAD = Pattern.compile("(# raw [0-9]+ )[a-z0-9-]+( [0-9a-f]+)");
    private static final String NAME = "<name>";
    private static final int LONGEST_FIRST_ROW = 1000;
    private static final int BUFFER = 1 << 16;

    private final Path folder;

    private final Form form;

    /** A folder to read, or to write as the solver does. */
    StoredFolder(final Path folder) {
        this(folder, Form.LIGHT);
    }

    /** A folder to write in this form; what is read may be in either. */
    StoredFolder(final Path folder, final Form form) {
        this.folder = folder;
        this.form = form;
    }

    /** How a file is written. */
    enum Form {
        /** As it is: larger, and read fastest. */
        PLAIN,
        /** Packed at the lowest level, as the solver writes it. */
        LIGHT
    }

    /** The names of all files without the ending for the packing, and the rows of those that were left out. */
    record Listed(List<String> files, List<String> leftOut) {}

    Listed listed() throws IOException, PackException {
        if (!Files.isRegularFile(this.folder.resolve(LIST))) {
            throw new PackException(
                    PackException.Code.MISSING_FILE, "the folder of the graph has no list of its files");
        }
        final List<String> files = new ArrayList<>();
        final List<String> leftOut = new ArrayList<>();
        for (final String row : Files.readAllLines(this.folder.resolve(LIST))) {
            if (row.contains(LEFT_OUT)) {
                leftOut.add(row);
            } else if (!row.startsWith("#")) {
                files.add(row.split("\t", 2)[0].replaceFirst("\\.gz$", ""));
            }
        }
        if (Set.copyOf(files).size() < files.size()) {
            throw new PackException(PackException.Code.UNKNOWN_FORM, "the list of the graph names a file twice");
        }
        return new Listed(files, leftOut);
    }

    /** The names of the flows that lie here, sorted; the list of a graph only says that they were left out. */
    List<String> flows() throws IOException {
        try (Stream<Path> all = Files.list(this.folder)) {
            return all.map(one -> String.valueOf(one.getFileName()).replaceFirst("\\.gz$", ""))
                    .filter(name -> FLOWS.matcher(name).matches())
                    .sorted()
                    .toList();
        }
    }

    /** The format and the run that the first rows of all these files name, as a first row without the file's name. */
    String run(final List<String> files) throws IOException {
        final Set<String> runs = new HashSet<>();
        for (final String name : files) {
            if (!KEY.equals(name)) {
                final String row = this.firstRow(name);
                final Matcher head = HEAD.matcher(row);
                if (head.matches()) {
                    runs.add(head.group(1) + NAME + head.group(2));
                }
            }
        }
        if (runs.size() != 1) {
            throw new IOException("files of no run or of several");
        }
        return runs.iterator().next();
    }

    /** Whether the list is there to its end, and every file of it with its size. Reads no file but the list. */
    boolean hasAllFiles() throws IOException {
        final List<FileFact> facts = this.facts();
        for (final FileFact fact : facts) {
            final Path path = this.folder.resolve(fact.file());
            if (!Files.isRegularFile(path) || Files.size(path) != fact.bytes()) {
                return false;
            }
        }
        return !facts.isEmpty();
    }

    /** Whether every file of the list has its checksum. Reads all of them. */
    boolean hasAllBytes() throws IOException {
        for (final FileFact fact : this.facts()) {
            if (!Checked.ofFile(this.folder.resolve(fact.file()), fact.file()).equals(fact)) {
                return false;
            }
        }
        return true;
    }

    /** The files of the list as they lie there; none if the list is missing, cut off or damaged. */
    private List<FileFact> facts() throws IOException {
        final Path list = this.folder.resolve(LIST);
        final List<String> rows = Files.isRegularFile(list) ? Files.readAllLines(list) : List.of();
        if (rows.isEmpty() || !rows.getLast().equals("# end " + (rows.size() - 2))) {
            return List.of();
        }
        final List<FileFact> facts = new ArrayList<>();
        for (final String row : rows.subList(1, rows.size() - 1)) {
            final String[] columns = row.split("\t", -1);
            if (columns.length == 3 && columns[1].matches("[0-9]{1,18}")) {
                facts.add(new FileFact(columns[0], Long.parseLong(columns[1]), columns[2]));
            } else if (!row.contains(LEFT_OUT)) {
                return List.of();
            }
        }
        return facts;
    }

    /** The file as it lies there. */
    Path path(final String name) {
        final Path plain = this.folder.resolve(name);
        return KEY.equals(name) || Files.exists(plain) ? plain : this.folder.resolve(name + ENDING);
    }

    /** Brings a file the solver wrote into the form of this folder; gives the size and checksum of its content. */
    FileFact adopt(final String name) throws IOException {
        if (KEY.equals(name) || this.form == Form.LIGHT) {
            try (InputStream in = this.open(name)) {
                return Checked.of(in, name);
            }
        }
        final Path packed = this.folder.resolve(name + ENDING);
        final FileFact fact;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(packed), BUFFER);
                Checked out = new Checked(this.create(name))) {
            in.transferTo(out);
            fact = out.fact(name);
        }
        Files.delete(packed);
        return fact;
    }

    /** The content of a file. */
    InputStream open(final String name) throws IOException {
        final Path path = this.path(name);
        final InputStream file = Files.newInputStream(path);
        return new BufferedInputStream(
                path.toString().endsWith(ENDING) ? new GZIPInputStream(file, BUFFER) : file, BUFFER);
    }

    /** What is written becomes the content of a file. */
    OutputStream create(final String name) throws IOException {
        final boolean isPlain = KEY.equals(name) || this.form == Form.PLAIN;
        final OutputStream file = new BufferedOutputStream(
                Files.newOutputStream(this.folder.resolve(isPlain ? name : name + ENDING)), BUFFER);
        return isPlain ? file : new BufferedOutputStream(new Light(file), BUFFER);
    }

    List<String> key() throws IOException {
        return Files.readAllLines(this.folder.resolve(KEY));
    }

    void writeKey(final List<String> rows) throws IOException {
        Files.writeString(this.folder.resolve(KEY), rows(rows));
    }

    /** Writes the list of the files: its first row has the run, which every file of a graph names in its own. */
    List<FileFact> writeList(final List<String> files, final List<String> leftOut) throws IOException {
        final List<FileFact> facts = new ArrayList<>();
        final List<String> rows = new ArrayList<>(leftOut);
        for (final String name : files) {
            final Path path = this.path(name);
            final FileFact fact = Checked.ofFile(path, String.valueOf(path.getFileName()));
            facts.add(fact);
            rows.add(fact.file() + "\t" + fact.bytes() + "\t" + fact.sha256());
        }
        rows.sort(null);
        final int count = rows.size();
        rows.addFirst(this.run(files).replace(NAME, "facts"));
        rows.add("# end " + count);
        Files.writeString(this.folder.resolve(LIST), rows(rows));
        return facts;
    }

    private String firstRow(final String name) throws IOException {
        try (InputStream in = this.open(name)) {
            final StringBuilder row = new StringBuilder();
            int one = in.read();
            while (one >= 0 && one != '\n' && row.length() < LONGEST_FIRST_ROW) {
                row.append((char) one);
                one = in.read();
            }
            return row.toString();
        }
    }

    /** The rows as the content of a file: each ends with a line feed on every machine. */
    static String rows(final List<String> rows) {
        return rows.isEmpty() ? "" : String.join("\n", rows) + "\n";
    }

    /** Packs at the lowest level: the files are read often and are never sent. */
    private static final class Light extends GZIPOutputStream {
        private Light(final OutputStream out) throws IOException {
            super(out, BUFFER);
            this.def.setLevel(Deflater.BEST_SPEED);
        }
    }
}
