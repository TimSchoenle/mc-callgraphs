package de.timscho.mccallgraphs.solve.start;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** What the solver can write while it runs, and what each message means for the result. */
final class Messages {

    private static final int COLUMNS = 6;
    private static final int TEXT = 4;
    private static final String THROWN = "throw";

    /** What stands for a value in a message: a numbered place, a place of a format, or the sign for joined texts. */
    private static final Pattern PLACE = Pattern.compile("\\{\\d*(?:,[^}]*)?\\}|§|%[-\\d.]*[a-zA-Z]");

    /** Words of an option that gives up, for a message nobody has sorted, and of work that broke off. */
    private static final Pattern GIVES_UP = Pattern.compile(
            "stands down|stood down|gives nothing: |not applied,|: off," + "|^BESIDE .* FAILED |^Exception in thread ");

    private final List<List<String>> stop;
    private final List<List<String>> suspect;

    private Messages(final List<List<String>> stop, final List<List<String>> suspect) {
        this.stop = stop;
        this.suspect = suspect;
    }

    /**
     * What a log says.
     *
     * @param stops lines in which a part of the analysis switches itself off
     * @param doubts lines that say that something may be missing
     */
    record Found(List<String> stops, List<String> doubts) {}

    static Messages read(final Path file) throws IOException, RefusedException {
        final List<List<String>> stop = new ArrayList<>();
        final List<List<String>> suspect = new ArrayList<>();
        for (final List<String> row : Table.read(file, COLUMNS)) {
            final String verdict = row.getFirst();
            if (row.get(2).equals(THROWN)) {
                continue;
            }
            if (verdict.equals("stop")) {
                stop.add(words(row.get(TEXT)));
            } else if (verdict.equals("suspect")) {
                suspect.add(words(row.get(TEXT)));
            }
        }
        if (stop.isEmpty() || suspect.isEmpty()) {
            throw new RefusedException(Fault.Kind.TABLE, file.getFileName() + ": no message that matters");
        }
        return new Messages(List.copyOf(stop), List.copyOf(suspect));
    }

    /** The fixed words of a message's first line in their order; anything may stand between them. */
    private static List<String> words(final String message) {
        final int end = message.indexOf("\\n");
        final String first = (end < 0 ? message : message.substring(0, end))
                .replace("\\t", "\t")
                .replace("\\\\", "\\")
                .strip();
        return Stream.of(PLACE.split(first, -1)).filter(one -> !one.isBlank()).toList();
    }

    /** Reads a log. */
    Found in(final Path log) throws IOException {
        final List<String> stops = new ArrayList<>();
        final List<String> doubts = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(log, StandardCharsets.UTF_8)) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (says(line, this.stop) || GIVES_UP.matcher(line).find()) {
                    stops.add(line.strip());
                } else if (says(line, this.suspect)) {
                    doubts.add(line.strip());
                }
            }
        }
        return new Found(List.copyOf(stops), List.copyOf(doubts));
    }

    private static boolean says(final String line, final List<List<String>> messages) {
        for (final List<String> words : messages) {
            int at = 0;
            for (final String word : words) {
                final int found = line.indexOf(word, at);
                if (found < 0) {
                    at = -1;
                    break;
                }
                at = found + word.length();
            }
            if (at >= 0 && !words.isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
