package de.timscho.mccallgraphs.solve.testing;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** Does the same work as computers in three time zones would. */
public final class Zones {

    private static final List<String> NAMES = List.of("UTC", "Europe/Berlin", "Asia/Tokyo");

    private Zones() {}

    /**
     * Work in one zone.
     *
     * @param <T> what it gives
     */
    @FunctionalInterface
    public interface Work<T> {

        /**
         * Does it.
         *
         * @param zone the name of the zone
         * @return the result
         * @throws IOException if a file cannot be read or written
         */
        T in(String zone) throws IOException;
    }

    /**
     * Does the work in each zone.
     *
     * @param <T> what it gives
     * @param work the work
     * @return the results by the name of the zone
     * @throws IOException if the work throws it
     */
    public static <T> Map<String, T> inEach(final Work<T> work) throws IOException {
        final TimeZone before = TimeZone.getDefault();
        final Map<String, T> results = new LinkedHashMap<>();
        try {
            for (final String name : NAMES) {
                TimeZone.setDefault(TimeZone.getTimeZone(name));
                results.put(name, work.in(name));
            }
        } finally {
            TimeZone.setDefault(before);
        }
        return results;
    }
}
