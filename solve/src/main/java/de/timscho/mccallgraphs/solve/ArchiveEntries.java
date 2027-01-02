package de.timscho.mccallgraphs.solve;

import java.time.LocalDateTime;
import java.util.zip.ZipEntry;

/** The entries of every archive this program writes, so that the same content gives the same bytes on every computer. */
public final class ArchiveEntries {

    /**
     * One fixed time without a time zone. It is two seconds after the earliest time the format can name: the earliest
     * one itself stands for "earlier than that", and Java then adds a second time, counted in the computer's time zone.
     */
    private static final LocalDateTime FIXED_TIME = LocalDateTime.of(1980, 1, 1, 0, 0, 2);

    private ArchiveEntries() {}

    /**
     * An entry to write.
     *
     * @param name its name in the archive
     * @return the entry, with the fixed time
     */
    public static ZipEntry named(final String name) {
        final ZipEntry entry = new ZipEntry(name);
        entry.setTimeLocal(FIXED_TIME);
        return entry;
    }
}
