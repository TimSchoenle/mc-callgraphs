package de.timscho.mccallgraphs.store;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The name of a released graph, such as {@code client-26.3-1}. It becomes part of an address and of messages, so nothing
 * of another form is taken.
 *
 * @param side client or server
 * @param version the version of the game
 * @param number the running number
 */
public record GraphName(String side, String version, int number) {

    private static final Pattern FORM =
            Pattern.compile("(client|server)-([0-9]{1,4}(?:\\.[0-9]{1,4}){1,3})-([1-9][0-9]{0,5})");

    /**
     * Reads a name.
     *
     * @param name the whole name
     * @return its parts
     * @throws StoreException if it has another form
     */
    public static GraphName of(final String name) throws StoreException {
        final Matcher parts = FORM.matcher(name);
        if (!parts.matches()) {
            throw new StoreException("no name of a graph: " + name + "; one looks like client-26.3-1");
        }
        return new GraphName(parts.group(1), parts.group(2), Integer.parseInt(parts.group(3)));
    }

    @Override
    public String toString() {
        return this.side + "-" + this.version + "-" + this.number;
    }
}
