package de.timscho.mccallgraphs.rules;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/** Runs all rules on a finished result and writes what they say into one file. */
public final class DerivedRules {
    /** The file that is written. */
    public static final String FILE = "derived.txt.gz";

    /**
     * The name of this state of the rules. It stands in the file, and a reader takes no answer of other rules. It is no
     * checksum of this code: a test holds one and fails after any change here. A change by which no row of any result
     * can differ keeps the name; any other change gets a new one.
     */
    static final String KEY = "6d6d77384814da156711056ec42fdd34f6da09d24e5d68085b18ba01c1ae1dfa";

    private DerivedRules() {}

    /**
     * Asks every rule.
     *
     * @param result the folder with the files the solver wrote
     * @param files the pinned files the result was made from
     * @return the answers, in the order of the file
     * @throws IOException if the result is damaged or a rule finds what cannot be
     */
    public static List<RuleAnswer> ask(final Path result, final ProgramFiles files) throws IOException {
        final RawResult raw = new RawResult(result);
        final RuleAnswer declared = DeclaredExceptions.answer(raw, files);
        return List.of(
                declared,
                JvmExceptions.answer(raw, declared.rows()),
                Joinings.answer(raw),
                GsonWrite.answer(raw, files),
                NativeHandles.answer(raw));
    }

    /**
     * Writes the answers, packed.
     *
     * @param result the folder with the files the solver wrote, which names the run
     * @param answers the answers of all rules
     * @param target the file to write, which must not be there
     * @throws IOException if a rule stands down, as a reader takes no such answer, or if the file cannot be written
     */
    public static void write(final Path result, final List<RuleAnswer> answers, final Path target) throws IOException {
        for (final RuleAnswer answer : answers) {
            if (answer.code() == RuleAnswer.STANDS_DOWN) {
                throw new IOException("the rule " + answer.rule() + " stands down");
            }
        }
        final List<String> rows = new ArrayList<>(List.of("rules\t" + KEY));
        for (final RuleAnswer answer : answers) {
            rows.add("rule\t" + answer.rule() + "\t" + answer.code() + "\t"
                    + answer.rows().size());
            rows.addAll(answer.rows());
        }
        final List<String> head = new RawResult(result).head();
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW))) {
            row(out, "# raw " + head.get(2) + " derived " + head.get(4));
            for (final String row : rows) {
                row(out, row);
            }
            row(out, "# end " + rows.size());
        }
    }

    private static void row(final OutputStream out, final String row) throws IOException {
        out.write((row + "\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * Writes what the rules noted, and why one stands down. It can name parts of the program, so it belongs into a private file.
     *
     * @param answers the answers of all rules
     * @param target the file to write
     * @throws IOException if the file cannot be written
     */
    public static void writeNotes(final List<RuleAnswer> answers, final Path target) throws IOException {
        try (BufferedWriter out = Files.newBufferedWriter(target, StandardCharsets.ISO_8859_1)) {
            for (final RuleAnswer answer : answers) {
                out.write("== " + answer.rule() + " " + answer.code() + " "
                        + answer.rows().size() + "\n");
                if (answer.code() == RuleAnswer.STANDS_DOWN) {
                    for (final String reason : answer.rows()) {
                        out.write(reason + "\n");
                    }
                }
                for (final String note : answer.notes()) {
                    out.write(note + "\n");
                }
            }
        }
    }
}
