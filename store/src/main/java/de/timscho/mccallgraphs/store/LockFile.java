package de.timscho.mccallgraphs.store;

import de.timscho.mccallgraphs.fetch.Checksum;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The file in a user's repository that fixes which graphs a build takes. Each row has the name of a graph, and the size
 * and the SHA-256 of the list of its files. That list has the size and checksum of everything else, so one row fixes
 * every byte. Lines that start with {@code #} are comments.
 */
public final class LockFile {

    private static final int COLUMNS = 3;
    /** The list has about a hundred rows. What a lock file allows is read into the memory. */
    private static final long LONGEST_LIST = 1 << 20;

    private final Map<String, Pin> pins;

    private LockFile(final Map<String, Pin> pins) {
        this.pins = pins;
    }

    /**
     * What a build may take as a graph.
     *
     * @param graph its name
     * @param bytes the size of the list of its files
     * @param sha256 the checksum of that list
     */
    public record Pin(GraphName graph, long bytes, String sha256) {

        /** As a row of the file. */
        @Override
        public String toString() {
            return this.graph + "\t" + this.bytes + "\t" + this.sha256;
        }
    }

    /**
     * Reads the file.
     *
     * @param text its content
     * @return the file
     * @throws StoreException if a row has another form or a graph has two
     */
    public static LockFile read(final String text) throws StoreException {
        final Map<String, Pin> pins = new LinkedHashMap<>();
        for (final String row : text.lines().toList()) {
            if (row.isBlank() || row.startsWith("#")) {
                continue;
            }
            final List<String> columns = List.of(row.split("\t", -1));
            if (columns.size() != COLUMNS || !columns.get(1).matches("[1-9][0-9]{0,9}")) {
                throw new StoreException(
                        "a row of the lock file has not the form name, bytes, SHA-256, split by tabs: " + row);
            }
            final Pin pin = new Pin(
                    GraphName.of(columns.getFirst()), Long.parseLong(columns.get(1)), checksum(columns.getLast(), row));
            if (pin.bytes() > LONGEST_LIST) {
                throw new StoreException("the lock file names a list of files that is too long: " + row);
            }
            if (pins.putIfAbsent(pin.graph().toString(), pin) != null) {
                throw new StoreException("the lock file names " + pin.graph() + " twice");
            }
        }
        return new LockFile(pins);
    }

    private static String checksum(final String value, final String row) throws StoreException {
        try {
            return Checksum.sha256(value).value();
        } catch (final IllegalArgumentException e) {
            throw new StoreException("a row of the lock file has no SHA-256: " + row, e);
        }
    }

    /**
     * What the file says of a graph.
     *
     * @param graph its name
     * @return the row
     * @throws StoreException if there is none
     */
    public Pin pin(final GraphName graph) throws StoreException {
        final Pin pin = this.pins.get(graph.toString());
        if (pin == null) {
            throw new StoreException("the lock file has no row for " + graph
                    + ". The notes of its release show the row. Check it before you take it over.");
        }
        return pin;
    }
}
