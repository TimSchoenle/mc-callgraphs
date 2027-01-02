package de.timscho.mccallgraphs.finish;

import de.timscho.mccallgraphs.packer.FileFact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The files of a finished run with the sizes and checksums that were noted when it ended. The run has two lists of its
 * facts, and both have to agree: the one the solver wrote beside them, and the one of the whole result.
 */
final class ResultList {
    static final String FLOWS = "flows.txt.gz";

    private static final String FACTS = "facts.txt";
    private static final String FOLDED = "folded.txt.gz";
    private static final int COLUMNS = 3;

    private final Path folder;
    private final Map<String, FileFact> files;

    private ResultList(final Path folder, final Map<String, FileFact> files) {
        this.folder = folder;
        this.files = files;
    }

    /** Reads the list of the whole result: a first row for a reader, then name, size and checksum. */
    static ResultList read(final Path folder) throws IOException {
        final List<String> rows = Files.readAllLines(folder.resolve("result.tsv"));
        final Map<String, FileFact> files = new TreeMap<>();
        for (final String row : rows.subList(Math.min(1, rows.size()), rows.size())) {
            final FileFact fact = parsed(row);
            if (files.put(fact.file(), fact) != null) {
                throw new IOException("the list of the result names a file twice: " + fact.file());
            }
        }
        return new ResultList(folder, files);
    }

    private static FileFact parsed(final String row) throws IOException {
        final String[] columns = row.split("\t", -1);
        if (columns.length != COLUMNS || !columns[1].matches("[0-9]{1,18}") || !columns[2].matches("[0-9a-f]{64}")) {
            throw new IOException("a list of the run has a row of another form: " + row);
        }
        return new FileFact(columns[0], Long.parseLong(columns[1]), columns[2]);
    }

    Path path(final String name) {
        return this.folder.resolve(name);
    }

    /** What the list says of a file. */
    FileFact fact(final String subfolder, final String name) throws IOException {
        final FileFact known = this.files.get(subfolder + "/" + name);
        if (known == null) {
            throw new IOException("the list of the result lacks " + subfolder + "/" + name);
        }
        return new FileFact(name, known.bytes(), known.sha256());
    }

    /** The checksum of a file that is read elsewhere has to be the one of the list. */
    void require(final String subfolder, final FileFact found) throws IOException {
        if (!this.fact(subfolder, found.file()).equals(found)) {
            throw new IOException(subfolder + "/" + found.file() + " is not the file the run has written");
        }
    }

    /**
     * The names of the files with facts, sorted, once the solver's own list, the list of the result and the folder name
     * the same ones.
     *
     * @param run the name of the run
     */
    List<String> facts(final String subfolder, final String run) throws IOException {
        final Set<String> names = this.ofSolver(subfolder, run);
        names.add(FACTS);
        final Set<String> listed = new HashSet<>();
        for (final String name : this.files.keySet()) {
            if (name.startsWith(subfolder + "/")) {
                listed.add(name.substring(subfolder.length() + 1));
            }
        }
        final Set<String> present = this.present(subfolder);
        if (!names.equals(listed) || !names.equals(present)) {
            throw new IOException("the lists of the run and its folder name different files with facts: the solver "
                    + new TreeSet<>(names) + ", the result " + new TreeSet<>(listed) + ", the folder "
                    + new TreeSet<>(present));
        }
        names.remove(FACTS);
        return names.stream().sorted().toList();
    }

    /**
     * The files of the solver's own list. It is written before the flows and the folded calls are whole: it says that
     * the flows are to come and does not name the folded calls.
     */
    private Set<String> ofSolver(final String subfolder, final String run) throws IOException {
        this.require(subfolder, Sums.fact(this.path(subfolder).resolve(FACTS), FACTS));
        final List<String> rows = Files.readAllLines(this.path(subfolder).resolve(FACTS));
        final int count = rows.size() - 2;
        if (count < 1
                || !rows.getLast().equals("# end " + count)
                || !rows.getFirst().endsWith(" facts " + run)) {
            throw new IOException("the solver's list of the facts is cut off or of another run");
        }
        final Set<String> names = new HashSet<>(List.of(FOLDED));
        for (final String row : rows.subList(1, rows.size() - 1)) {
            if (row.equals(FLOWS + "\tto come")) {
                names.add(FLOWS);
            } else {
                // a row FAULT has another form, so it is refused here: such facts are not to be used
                final FileFact fact = parsed(row);
                this.require(subfolder, fact);
                names.add(fact.file());
            }
        }
        if (!names.contains(FLOWS)) {
            throw new IOException("the solver's list of the facts does not speak of the flows");
        }
        return names;
    }

    private Set<String> present(final String subfolder) throws IOException {
        final Set<String> names = new HashSet<>();
        try (Stream<Path> all = Files.list(this.path(subfolder))) {
            all.forEach(path -> names.add(Objects.toString(path.getFileName())));
        }
        return names;
    }
}
