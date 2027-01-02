package de.timscho.mccallgraphs.fetch;

import java.net.URI;
import java.util.List;

/**
 * A file as a list names it.
 *
 * @param address where it is
 * @param size its size in bytes
 * @param checksums the checksums it must have, all of them and at least one; SHA-256 wherever the list gives one
 */
public record WantedFile(URI address, long size, List<Checksum> checksums) {

    /** Refuses a file nobody could check. */
    public WantedFile {
        checksums = List.copyOf(checksums);
        if (size < 0) {
            throw new IllegalArgumentException("the size of " + address + " is " + size);
        }
        if (checksums.isEmpty()) {
            throw new IllegalArgumentException("no checksum for " + address);
        }
    }
}
