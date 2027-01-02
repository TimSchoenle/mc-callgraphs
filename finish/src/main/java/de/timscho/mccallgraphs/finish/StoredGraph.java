package de.timscho.mccallgraphs.finish;

import de.timscho.mccallgraphs.packer.FileFact;
import de.timscho.mccallgraphs.rules.DerivedRules;
import de.timscho.mccallgraphs.rules.ProgramFiles;
import de.timscho.mccallgraphs.rules.RuleAnswer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * Makes the stored graph, the form a reader opens, from a finished run: the solver's files as they are, without the
 * large flows; what the rules add; the key; and the list of them all. Nothing of a damaged or mixed run is taken.
 */
final class StoredGraph {
    private static final String RAW = "raw2";
    private static final String MERGED = "merged";
    private static final String ARRAYS = "merged-arrays.txt.gz";
    private static final String KEY = "key.txt";

    private final Path run;
    private final RunCommand command;
    private final Path target;
    private final Map<String, String> listed = new TreeMap<>();

    /**
     * A graph to be made.
     *
     * @param run the folder of the run
     * @param command what it was started with
     * @param target the folder to write, which must not exist
     */
    StoredGraph(final Path run, final RunCommand command, final Path target) {
        this.run = run;
        this.command = command;
        this.target = target;
    }

    /**
     * Makes it.
     *
     * @param notes the private file for what the rules note
     * @return the answers of the rules
     */
    List<RuleAnswer> make(final Path notes) throws IOException {
        final Path key = this.run.resolve("graph").resolve("key.pending");
        final ResultList result = ResultList.read(this.run);
        result.require("graph", Sums.fact(key, "key.pending"));
        RunKey.read(key).requireOf(this.command);
        final List<String> facts = result.facts(RAW, this.command.run());
        Files.createDirectory(this.target);
        for (final String name : facts) {
            final Path file = result.path(RAW).resolve(name);
            this.requireOfRun(file, name);
            if (name.equals(ResultList.FLOWS)) {
                this.leaveOut(result, file);
            } else {
                final FileFact fact = Sums.copy(file, this.target.resolve(name));
                result.require(RAW, fact);
                this.list(fact);
            }
        }
        final FileFact arrays = Sums.copy(result.path(MERGED).resolve(ARRAYS), this.target.resolve(ARRAYS));
        result.require(MERGED, arrays);
        this.list(arrays);
        MergedArrays.requireFit(this.target.resolve(ARRAYS), this.target.resolve("objects.txt.gz"));
        final List<RuleAnswer> answers = this.derive(notes);
        Files.copy(key, this.target.resolve(KEY));
        this.list(Sums.fact(this.target.resolve(KEY), KEY));
        this.finish();
        return answers;
    }

    /** Every file names its content and its run in the first row. */
    private void requireOfRun(final Path file, final String name) throws IOException {
        final String wanted = name.substring(0, name.indexOf('.')) + " " + this.command.run() + "\n";
        final byte[] head;
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            head = in.readNBytes("# raw 3 ".length() + wanted.length());
        }
        if (!new String(head, StandardCharsets.ISO_8859_1).matches("# raw [0-9] " + wanted)) {
            throw new IOException(name + " is of another run or kind than its place says");
        }
    }

    /** The flows are too large to be stored; the list tells their checksum and how many rows they have. */
    private void leaveOut(final ResultList result, final Path flows) throws IOException {
        final long rows;
        final FileFact fact;
        try (Sums.Summed summed = Sums.open(flows);
                FactRows in = new FactRows(summed)) {
            while (in.next()) {
                // only counted
            }
            rows = in.count();
            fact = new FileFact(ResultList.FLOWS, Files.size(flows), summed.toEnd());
        }
        result.require(RAW, fact);
        this.listed.put(fact.file(), "left out\t" + fact.bytes() + "\t" + fact.sha256() + "\t" + rows);
    }

    private List<RuleAnswer> derive(final Path notes) throws IOException {
        final Path raw = this.run.resolve(RAW);
        final List<RuleAnswer> answers = DerivedRules.ask(
                raw,
                new ProgramFiles(
                        this.command.program(),
                        this.command.libraries().stream()
                                .map(RunCommand.Library::jar)
                                .toList(),
                        this.command.runtime()));
        DerivedRules.writeNotes(answers, notes);
        final Path derived = this.target.resolve(DerivedRules.FILE);
        DerivedRules.write(raw, answers, derived);
        this.list(Sums.fact(derived, DerivedRules.FILE));
        return answers;
    }

    private void list(final FileFact fact) {
        this.listed.put(fact.file(), fact.bytes() + "\t" + fact.sha256());
    }

    /** Writes the list, and reads every file once more from the disk. */
    private void finish() throws IOException {
        final List<String> rows = new ArrayList<>();
        final String solved =
                Files.readAllLines(this.run.resolve(RAW).resolve("facts.txt")).getFirst();
        rows.add(solved);
        this.listed.forEach((file, row) -> rows.add(file + "\t" + row));
        rows.add("# end " + this.listed.size());
        Files.writeString(this.target.resolve("facts.txt"), String.join("\n", rows) + "\n");
        for (final Map.Entry<String, String> one : this.listed.entrySet()) {
            if (!one.getKey().equals(ResultList.FLOWS)) {
                final FileFact fact = Sums.fact(this.target.resolve(one.getKey()), one.getKey());
                if (!one.getValue().equals(fact.bytes() + "\t" + fact.sha256())) {
                    throw new IOException(one.getKey() + " reads back different from what was written");
                }
            }
        }
    }
}
