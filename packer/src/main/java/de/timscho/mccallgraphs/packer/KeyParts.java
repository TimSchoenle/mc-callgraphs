package de.timscho.mccallgraphs.packer;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The key of a run in its two published parts: the inputs, which are names of public files and checksums and stay
 * readable, and the settings, which name classes of the game and go out as numbers.
 *
 * @param inputs the readable rows, in the order of the key
 * @param settings the other rows, each with its place in the key in front
 */
record KeyParts(List<String> inputs, List<String> settings) {
    private static final Set<String> READABLE = Set.of(
            "client",
            "client-java",
            "data",
            "dump-plugin",
            "entries",
            "format",
            "java-packages-closed",
            "jdk",
            "lib",
            "solve-plugin",
            "static-final-own-stores",
            "system",
            "table",
            "taie",
            "text-plugin",
            "unified-summaries");

    static KeyParts of(final List<String> key) {
        final List<String> inputs = new ArrayList<>();
        final List<String> settings = new ArrayList<>();
        for (int i = 0; i < key.size(); i++) {
            final String row = key.get(i);
            if (READABLE.contains(row.split(" ", 2)[0])) {
                inputs.add(row);
            } else {
                settings.add(i + "\t" + row);
            }
        }
        return new KeyParts(inputs, settings);
    }

    /** The rows of the key. */
    List<String> key() throws PackException {
        final List<String> key = new ArrayList<>(this.inputs);
        for (final String row : this.settings) {
            final int tab = row.indexOf('\t');
            final String place = tab > 0 ? row.substring(0, tab) : "";
            if (!place.matches("[0-9]{1,6}") || Integer.parseInt(place) > key.size()) {
                throw new PackException(PackException.Code.UNKNOWN_FORM, "a row of the settings without its place");
            }
            key.add(Integer.parseInt(place), row.substring(tab + 1));
        }
        return key;
    }
}
