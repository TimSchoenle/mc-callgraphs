package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** The checks of a finished run that need nothing but its own files. */
final class RunChecks {

    /** The lines the example expects; no version of the game has this file. */
    static final String KNOWN_STOPS = "known-stops.tsv";

    /** The check that somebody has read every library. */
    static final String LIBRARIES = "every library is read";

    /** The check that each native method which could get an object of the game has a reason why it is harmless. */
    static final String NATIVES = "no native method may call back unseen";

    /** The check that no class is missing that belongs to a file of the release. */
    static final String MISSING = "no missing class is one of the release";

    private static final String OFFSETS = "fields of memory offsets";

    private final Repository repository;
    private final RunFolder folder;
    private final List<Row> rows = new ArrayList<>();

    private RunChecks(final Repository repository, final RunFolder folder) {
        this.repository = repository;
        this.folder = folder;
    }

    /** What a check found. */
    enum Verdict {
        GREEN,
        RED,
        NOT_RUN
    }

    /**
     * One check.
     *
     * @param name what is checked
     * @param verdict what was found
     * @param said counts and checksums, no name of the game
     */
    record Row(String name, Verdict verdict, String said) {

        @Override
        public String toString() {
            return this.name + "\t" + this.verdict + "\t" + this.said;
        }
    }

    /**
     * Runs all checks and writes them down.
     *
     * @throws RefusedException if there is no run that ended well
     */
    static List<Row> run(final Repository repository, final RunFolder folder) throws IOException, RefusedException {
        if (!Files.exists(folder.ended())) {
            throw new RefusedException(Fault.Kind.RESULT, "there is no run that ended well");
        }
        if (!trialOf(folder).equals(repository.trial())) {
            throw new RefusedException(
                    Fault.Kind.USE, "the run and this check name another trial, or only one names any");
        }
        final RunChecks checks = new RunChecks(repository, folder);
        checks.world();
        checks.messages();
        checks.rows.add(libraries(folder));
        checks.rows.add(natives(folder));
        checks.rows.add(offsets(folder));
        checks.rows.add(missing(folder));
        checks.facts();
        checks.calls();
        Table.write(folder.checks(), checks.rows.stream().map(Row::toString).toList());
        return List.copyOf(checks.rows);
    }

    private static Optional<String> trialOf(final RunFolder folder) throws IOException {
        return Files.exists(folder.trial())
                ? Optional.of(Table.lines(folder.trial()).getFirst())
                : Optional.empty();
    }

    private void world() throws IOException, RefusedException {
        final Optional<String> wanted = this.repository.world();
        final Progress progress = new Progress(this.folder.log());
        progress.update();
        final String said = progress.world().orElse("nothing about the classes that were read");
        if (wanted.isEmpty()) {
            this.rows.add(new Row("classes read", Verdict.NOT_RUN, said));
        } else {
            this.add("classes read", progress.world().equals(wanted), said);
        }
    }

    private void messages() throws IOException, RefusedException {
        final Messages.Found found = Messages.read(this.repository.messages()).in(this.folder.log());
        final List<String> known = new ArrayList<>();
        for (final List<String> row : this.repository.rows("known-doubts.tsv", 4)) {
            known.add(row.get(2));
        }
        final List<String> unknown = found.doubts().stream()
                .filter(line -> known.stream().noneMatch(line::contains))
                .toList();
        this.stops(found.stops());
        this.add(
                "no new doubt",
                unknown.isEmpty(),
                unknown.size() + " new, " + (found.doubts().size() - unknown.size()) + " known");
        Table.write(
                this.folder.root().resolve("messages.txt"),
                Stream.concat(
                                found.stops().stream().map(line -> "off\t" + line),
                                unknown.stream().map(line -> "doubt\t" + line))
                        .toList());
    }

    /**
     * No option may have switched itself off. Only the example names the lines it expects, as it has none of the libraries
     * these options are about; then exactly these lines must be there.
     */
    private void stops(final List<String> found) throws IOException, RefusedException {
        final List<String> expected = this.repository.rows(KNOWN_STOPS, 3).stream()
                .map(row -> row.get(1))
                .toList();
        final Set<String> differing = differing(found, expected);
        this.add(
                "nothing switched itself off",
                differing.isEmpty(),
                differing.size() + " lines beside the " + expected.size() + " expected ones");
    }

    /** The lines that only one of the two has; an expected one that is not there is marked. */
    static Set<String> differing(final List<String> found, final List<String> expected) {
        final Set<String> differing = new TreeSet<>(found);
        for (final String line : expected) {
            if (!differing.remove(line)) {
                differing.add("missing: " + line);
            }
        }
        return differing;
    }

    /** Somebody must have read every library: what an unread one does by reflection is missing without a word. */
    static Row libraries(final RunFolder folder) throws IOException {
        final int unread = Table.lines(folder.unread()).size();
        return row(LIBRARIES, unread == 0, "not read: " + unread + " libraries");
    }

    /** Nobody may have left out a native method that could call a method of the game. */
    static Row natives(final RunFolder folder) throws IOException {
        final List<String> found = Table.lines(folder.natives());
        final long unread = found.stream()
                .filter(line -> line.startsWith(OpenNatives.Reason.UNREAD.words() + "\t"))
                .count();
        return row(NATIVES, unread == 0, "not read: " + unread + " of " + found.size() + " native methods");
    }

    /**
     * Says for how many methods the run read from the bytecode which fields their memory offsets mean. That is no fault:
     * where the bytecode does not tell, every field counts, so the graph is wider and nothing is missing.
     */
    static Row offsets(final RunFolder folder) throws IOException {
        int settled = 0;
        int wide = 0;
        try (BufferedReader log = LogText.open(folder.log())) {
            for (String line = log.readLine(); line != null; line = log.readLine()) {
                if (line.contains(RunAccess.OFFSETS_SETTLED)) {
                    settled++;
                    wide += line.endsWith(": " + RunAccess.EVERY_FIELD) ? 1 : 0;
                }
            }
        }
        return row(OFFSETS, true, settled + " methods without a row, every field for " + wide + " of them");
    }

    /** A class that is named and was not found must belong to a library the release does not have. */
    static Row missing(final RunFolder folder) throws IOException {
        final MissingClasses missing = MissingClasses.of(folder.log(), folder.held());
        Table.write(folder.missing(), missing.lines());
        return row(MISSING, missing.broken().isEmpty(), missing.said());
    }

    /** The result must be as the run left it. */
    private void facts() throws IOException, RefusedException {
        final List<String> faults = ResultFiles.faults(this.folder);
        this.add("result as the run left it", faults.isEmpty(), faults.size() + " files differ");
    }

    private void calls() throws IOException, RefusedException {
        final String held = GraphCalls.checksum(this.folder.graph());
        final Optional<String> wanted = AcceptedGraph.calls(this.repository);
        if (wanted.isEmpty()) {
            this.rows.add(new Row("same calls as the accepted graph", Verdict.NOT_RUN, held));
        } else {
            this.add("same calls as the accepted graph", held.equals(wanted.get()), held);
        }
    }

    private void add(final String name, final boolean green, final String said) {
        this.rows.add(row(name, green, said));
    }

    private static Row row(final String name, final boolean green, final String said) {
        return new Row(name, green ? Verdict.GREEN : Verdict.RED, said);
    }
}
