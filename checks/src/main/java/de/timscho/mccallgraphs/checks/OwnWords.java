package de.timscho.mccallgraphs.checks;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The words a published graph may hold as they are: names and settings of the solver and of our plug-ins. The list names
 * each word with its origin and is read by a person before a release. It holds whole words only.
 */
public final class OwnWords {
    /**
     * The package of this project. It may stand in a published graph only as a whole, with a point and a name behind it:
     * none of its parts is on the list.
     */
    public static final String PACKAGE = "de.timscho.mccallgraphs";

    private static final String LIST = "own-words.tsv";
    private static final Pattern WORD = Pattern.compile("[A-Za-z]+[0-9]?[A-Za-z]*");

    private OwnWords() {}

    /**
     * Reads the list.
     *
     * @return the words
     * @throws IOException if the list is missing or a row is not one whole word and its origin
     */
    public static Set<String> read() throws IOException {
        try (InputStream in = OwnWords.class.getResourceAsStream(LIST)) {
            if (in == null) {
                throw new IOException("the list of own words is missing");
            }
            final BufferedReader rows = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
            return of(rows.lines().toList());
        }
    }

    static Set<String> of(final List<String> rows) throws IOException {
        final Set<String> words = new HashSet<>();
        for (final String row : rows) {
            if (row.isBlank() || row.startsWith("#")) {
                continue;
            }
            final int tab = row.indexOf('\t');
            if (tab < 0
                    || row.substring(tab).isBlank()
                    || !WORD.matcher(row.substring(0, tab)).matches()) {
                throw new IOException("a row of the list of own words is not one whole word and its origin");
            }
            if (!words.add(row.substring(0, tab))) {
                throw new IOException("the list of own words holds a word twice");
            }
        }
        return Set.copyOf(words);
    }
}
