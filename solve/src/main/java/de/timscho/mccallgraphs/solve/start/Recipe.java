package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Everything needed to make a graph again, in one readable file that the run writes itself.
 *
 * <p>Each row has seven columns: part, name, value, bytes, SHA-1, SHA-256 and address; what a row does not have is a
 * {@code -}. The parts are those of {@link Part}. A graph made again must have the same rows; only the rows of the part
 * {@code machine} may differ.
 *
 * @param rows the rows in their order
 */
record Recipe(List<Row> rows) {

    /** The version of this form. */
    static final String FORM = "1";

    private static final int COLUMNS = 7;
    private static final String NONE = "-";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** What a row is about. */
    enum Part {
        /** The form of the file, the version and the side of the game, and the heap. */
        RECIPE,
        /** A file of the game, with its official address. */
        INPUT,
        /** The Java the solver ran on, with its official address. */
        JAVA,
        /** The commits of this repository and of Tai-e. */
        SOURCE,
        /** A jar of the solver. */
        SOLVER,
        /** An option of the analysis. */
        OPTION,
        /** A file of ours the run read; it lies beside the recipe. */
        FILE,
        /** An argument of the command, in its order. */
        COMMAND,
        /** What came out: counts and checksums. */
        RESULT,
        /** What may differ between two machines: time, memory, number of threads. */
        MACHINE
    }

    /** One row. */
    record Row(Part part, String name, String value, String bytes, String sha1, String sha256, String address) {

        static Row value(final Part part, final String name, final String value) {
            return new Row(part, name, value, NONE, NONE, NONE, NONE);
        }

        static Row file(final Part part, final String name, final Path file) throws IOException {
            return new Row(part, name, NONE, Long.toString(Files.size(file)), NONE, Digests.of(file), NONE);
        }

        @Override
        public String toString() {
            return String.join(
                    "\t", this.part.name(), this.name, this.value, this.bytes, this.sha1, this.sha256, this.address);
        }

        private String key() {
            return this.part + " " + this.name;
        }

        /** What a row of its part must have. */
        private void judge(final List<String> faults) {
            if (this.part == Part.INPUT || this.part == Part.JAVA) {
                if (!this.address.startsWith("https://")) {
                    faults.add("no address for " + this.key());
                }
            }
            if (this.part == Part.INPUT
                    || this.part == Part.JAVA
                    || this.part == Part.SOLVER
                    || this.part == Part.FILE) {
                if (!SHA256.matcher(this.sha256).matches()) {
                    faults.add("no SHA-256 for " + this.key());
                }
            } else if (this.value.equals(NONE)) {
                faults.add("no value for " + this.key());
            }
        }
    }

    Recipe {
        rows = List.copyOf(rows);
    }

    /** The value of a row that has one. */
    String value(final Part part, final String name) throws RefusedException {
        for (final Row row : this.rows) {
            if (row.part() == part && row.name().equals(name)) {
                return row.value();
            }
        }
        throw new RefusedException(Fault.Kind.RECIPE, "the recipe names no " + name);
    }

    void write(final Path file) throws IOException, RefusedException {
        this.judge();
        final List<String> lines = new ArrayList<>(List.of("# part\tname\tvalue\tbytes\tSHA-1\tSHA-256\taddress"));
        this.rows.forEach(row -> lines.add(row.toString()));
        Table.write(file, lines);
    }

    static Recipe read(final Path file) throws IOException, RefusedException {
        final Recipe recipe = new Recipe(rows(file));
        recipe.judge();
        return recipe;
    }

    /** The rows of a file, which may be a part of a recipe only. */
    static List<Row> rows(final Path file) throws IOException, RefusedException {
        final List<Row> rows = new ArrayList<>();
        for (final List<String> row : Table.read(file, COLUMNS)) {
            rows.add(new Row(
                    part(row.getFirst()), row.get(1), row.get(2), row.get(3), row.get(4), row.get(5), row.get(6)));
        }
        return List.copyOf(rows);
    }

    private static Part part(final String word) throws RefusedException {
        for (final Part part : Part.values()) {
            if (part.name().equals(word)) {
                return part;
            }
        }
        throw new RefusedException(Fault.Kind.RECIPE, "the recipe has an unknown part " + word);
    }

    /** Refuses a recipe from which nobody could make the graph again. */
    private void judge() throws RefusedException {
        final List<String> faults = new ArrayList<>();
        final Set<String> keys = new HashSet<>();
        final Set<Part> parts = new HashSet<>();
        for (final Row row : this.rows) {
            row.judge(faults);
            parts.add(row.part());
            if (!keys.add(row.key())) {
                faults.add("twice: " + row.key());
            }
        }
        for (final Part part : Part.values()) {
            if (!parts.contains(part)) {
                faults.add("no row of the part " + part);
            }
        }
        if (this.rows.isEmpty() || !this.value(Part.RECIPE, "form").equals(FORM)) {
            faults.add("the form of the recipe is not " + FORM);
        }
        if (!faults.isEmpty()) {
            throw new RefusedException(Fault.Kind.RECIPE, faults);
        }
    }

    /**
     * What differs from another recipe in the given parts, each difference as a line.
     *
     * @param parts the parts that are compared
     */
    List<String> differences(final Recipe other, final Set<Part> parts) {
        final List<String> faults = new ArrayList<>();
        final List<Row> mine = this.of(parts);
        final List<Row> others = other.of(parts);
        final Set<Row> held = new LinkedHashSet<>(others);
        mine.stream().filter(row -> !held.contains(row)).forEach(row -> faults.add("only in the recipe: " + row));
        final Set<Row> wanted = new LinkedHashSet<>(mine);
        others.stream().filter(row -> !wanted.contains(row)).forEach(row -> faults.add("only in this run: " + row));
        if (faults.isEmpty() && !mine.equals(others)) {
            faults.add("the same rows in another order");
        }
        return List.copyOf(faults);
    }

    private List<Row> of(final Set<Part> parts) {
        return this.rows.stream().filter(row -> parts.contains(row.part())).toList();
    }
}
