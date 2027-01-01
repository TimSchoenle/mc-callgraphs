package de.timscho.mccallgraphs.packer;

import java.util.List;

/**
 * The result of a step that ended well.
 *
 * @param files the files it wrote, sorted by name
 * @param millis how long it took
 */
public record Outcome(List<FileFact> files, long millis) {

    /** Copies the list. */
    public Outcome {
        files = List.copyOf(files);
    }
}
