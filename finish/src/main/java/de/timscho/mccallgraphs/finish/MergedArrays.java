package de.timscho.mccallgraphs.finish;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * An array that reflection makes of a type out of too many is one object for all of them, and a list says for which. An
 * object of that kind without its row, or a row without its object, would be read as an array of one type.
 */
final class MergedArrays {
    private static final String FORM = "# merged 1";
    private static final String MERGED = "mock MergedReflectiveArray ";

    private MergedArrays() {}

    /** Refuses a list that does not fit the objects. */
    static void requireFit(final Path list, final Path objects) throws IOException {
        final Set<String> named = named(list);
        final Set<String> found = new HashSet<>();
        try (FactRows rows = new FactRows(Files.newInputStream(objects))) {
            while (rows.next()) {
                final String text = rows.row().split("\t", -1)[1];
                if (text.startsWith(MERGED)) {
                    found.add(text);
                }
            }
        }
        if (!named.equals(found)) {
            throw new IOException("the run has " + found.size() + " merged arrays, and their list has " + named.size()
                    + " or others");
        }
    }

    /** The arrays of the rows {@code A <list> <array>}; each list {@code L <number> <size>} has its types below it. */
    private static Set<String> named(final Path list) throws IOException {
        final Set<String> named = new HashSet<>();
        int lists = 0;
        long types = 0;
        // The last row counts lists and arrays in a way of its own, so the rows are read here.
        try (var in = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(Files.newInputStream(list)), StandardCharsets.ISO_8859_1))) {
            if (!FORM.equals(in.readLine())) {
                throw new IOException("the list of the merged arrays has another form");
            }
            for (String row = in.readLine(); row != null; row = in.readLine()) {
                final String[] cells = row.split(" ", 3);
                switch (cells[0]) {
                    case "" -> types--;
                    case "L" -> {
                        require(types == 0 && Integer.parseInt(cells[1]) == lists);
                        types = Long.parseLong(cells[2]);
                        lists++;
                    }
                    case "A" -> require(types == 0 && Integer.parseInt(cells[1]) < lists && named.add(cells[2]));
                    case "#" -> {
                        require(types == 0
                                && row.equals("# end " + lists + " " + named.size())
                                && in.readLine() == null);
                        return named;
                    }
                    default -> require(false);
                }
            }
        }
        throw new IOException("the list of the merged arrays is cut off");
    }

    private static void require(final boolean isRight) throws IOException {
        if (!isRight) {
            throw new IOException("the list of the merged arrays is damaged");
        }
    }
}
