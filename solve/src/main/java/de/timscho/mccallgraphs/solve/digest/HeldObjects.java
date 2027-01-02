package de.timscho.mccallgraphs.solve.digest;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What the files {@code variables} and {@code sets} say some variables hold. */
final class HeldObjects {

    private static final int NONE = -1;

    private final long[] asked;
    private final int[] setOf;
    private final Numbers sets;
    private final int[] starts;
    private final Map<List<Integer>, Mark> unions = new HashMap<>();

    /**
     * Reads both files.
     *
     * @param folder the folder with the files
     * @param methods the numbers of the methods by their names
     * @param asked the variables that will be asked for
     */
    HeldObjects(final Path folder, final Map<String, Integer> methods, final Longs asked) throws IOException {
        this.asked = asked.distinct();
        this.setOf = new int[this.asked.length];
        Arrays.fill(this.setOf, NONE);
        final Numbers in = new Numbers(folder.resolve("variables.bin.gz"));
        for (int left = in.next(); left > 0; left--) {
            final int method = methods.getOrDefault(in.text(), NONE);
            for (int variables = in.next(); variables > 0; variables--) {
                final int variable = in.next() - 1;
                for (int contexts = in.next(); contexts > 0; contexts--) {
                    final int context = in.next();
                    final int set = in.next();
                    final int place =
                            method < 0 || variable < 0 ? NONE : this.placeOf(Spot.of(method, variable, context));
                    if (place >= 0) {
                        this.setOf[place] = set;
                    }
                }
            }
        }
        this.sets = new Numbers(folder.resolve("sets.bin.gz"));
        final Longs begins = new Longs();
        while (this.sets.hasMore()) {
            begins.add(this.sets.place());
            for (int left = this.sets.next(); left > 0; left--) {
                this.sets.next();
            }
        }
        this.starts = new int[begins.size()];
        Arrays.setAll(this.starts, index -> (int) begins.get(index));
    }

    private int placeOf(final long spot) {
        return Arrays.binarySearch(this.asked, spot);
    }

    private int setOf(final long spot) {
        final int place = this.placeOf(spot);
        return place < 0 ? NONE : this.setOf[place];
    }

    boolean holdsSomething(final long spot) throws IOException {
        final int set = this.setOf(spot);
        if (set == NONE) {
            return false;
        }
        this.sets.goTo(this.starts[set]);
        return this.sets.next() > 0;
    }

    /** The mark of all objects that the variables hold together. */
    Mark union(final long[] spots) throws IOException {
        final List<Integer> chosen = Arrays.stream(spots)
                .mapToInt(this::setOf)
                .filter(set -> set != NONE)
                .sorted()
                .distinct()
                .boxed()
                .toList();
        final Mark known = this.unions.get(chosen);
        if (known != null) {
            return known;
        }
        final BitSet whole = new BitSet();
        for (final int set : chosen) {
            this.sets.goTo(this.starts[set]);
            int object = 0;
            for (int left = this.sets.next(); left > 0; left--) {
                object += this.sets.next();
                whole.set(object);
            }
        }
        final Mark mark = Mark.of(whole.toByteArray());
        this.unions.put(chosen, mark);
        return mark;
    }
}
