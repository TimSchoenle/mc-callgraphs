package de.timscho.mccallgraphs.rules.sample;

import java.util.List;

/** What the small program writes as JSON. */
public final class Values {
    private final Kept kept = new Kept(1);
    private final List<String> names = List.of();

    /** Is written. */
    public record Kept(int size) {}

    /** Is never written. */
    public record Other(long size) {}

    @Override
    public String toString() {
        return this.kept + String.join(" ", this.names);
    }
}
