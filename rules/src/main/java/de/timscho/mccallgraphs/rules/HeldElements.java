package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;

/** What the collections in some fields hold, by the sets of the solve. */
final class HeldElements {
    private final RawResult raw;
    private final ClassTable classes;
    private final ObjectTypes objects;

    /** For each class whether its objects are a part of a collection: one of a library, or an array. */
    private final Map<String, Boolean> parts = new HashMap<>();

    /** The sets a field holds, by the place of the field. */
    private final Map<Integer, Set<Integer>> ofFields = new HashMap<>();

    /** The sets inside a part of a collection. */
    private final Map<Integer, IntList> inside = new HashMap<>();

    private final Map<Integer, int[]> members = new HashMap<>();

    /**
     * A class that a collection holds.
     *
     * @param type its name
     * @param kind how the object came to be
     */
    record Element(String type, String kind) implements Comparable<Element> {

        @Override
        public int compareTo(final Element other) {
            final int byType = this.type.compareTo(other.type);
            return byType != 0 ? byType : this.kind.compareTo(other.kind);
        }
    }

    private HeldElements(final RawResult raw) throws IOException {
        this.raw = raw;
        this.classes = raw.classes();
        this.objects = raw.objects();
    }

    /** The classes in the collections of these fields that the field does not declare, each with the fields. */
    static Map<Element, Set<String>> foreign(final RawResult raw, final Map<String, Set<String>> declared)
            throws IOException, StandsDownException {
        final HeldElements held = new HeldElements(raw);
        final Map<String, Integer> places = new TreeMap<>();
        for (final String field : declared.keySet()) {
            final int place = raw.fields().indexOf(field);
            if (place < 0) {
                throw new StandsDownException("a field without a row: " + field);
            }
            places.put(field, place);
            held.ofFields.put(place, new HashSet<>());
        }
        held.readHeap();
        held.readSets();
        final Map<Element, Set<String>> foreign = new TreeMap<>();
        places.forEach((field, place) -> {
            final Set<String> types = Objects.requireNonNull(declared.get(field));
            for (final Element one : held.foreignIn(Objects.requireNonNull(held.ofFields.get(place)), types)) {
                foreign.computeIfAbsent(one, _ -> new TreeSet<>()).add(field);
            }
        });
        return foreign;
    }

    private boolean isPart(final int object) {
        return this.parts.computeIfAbsent(
                this.objects.type(object),
                name -> name.endsWith("]")
                        || name.startsWith("java/util/")
                        || name.startsWith("com/google/common/collect/")
                        || name.startsWith("it/unimi/dsi/fastutil/"));
    }

    private void readHeap() throws IOException {
        this.raw.heap(
                (field, object, set) -> {
                    final Set<Integer> held = this.ofFields.get(field);
                    if (held != null) {
                        held.add(set);
                    }
                    this.keepInside(object, set);
                },
                this::keepInside);
    }

    private void keepInside(final int object, final int set) {
        if (this.isPart(object)) {
            this.inside.computeIfAbsent(object, _ -> new IntList()).add(set);
        }
    }

    /** Reads the sets that can be reached from the fields, level by level; all at once they would not fit. */
    private void readSets() throws IOException {
        final BitSet seen = new BitSet(this.objects.size());
        final Set<Integer> next = new HashSet<>();
        this.ofFields.values().forEach(next::addAll);
        while (!next.isEmpty()) {
            final Map<Integer, int[]> read = this.raw.members(next);
            this.members.putAll(read);
            next.clear();
            for (final int[] set : read.values()) {
                for (final int object : set) {
                    if (!seen.get(object)) {
                        seen.set(object);
                        this.eachInside(object, one -> {
                            if (!this.members.containsKey(one)) {
                                next.add(one);
                            }
                        });
                    }
                }
            }
        }
    }

    private void eachInside(final int object, final IntConsumer take) {
        final @Nullable IntList sets = this.inside.get(object);
        for (int i = 0; sets != null && i < sets.size(); i++) {
            take.accept(sets.get(i));
        }
    }

    /** Goes through all parts of the collections in these sets; a declared class is not looked into. */
    private Set<Element> foreignIn(final Set<Integer> sets, final Set<String> declared) {
        final Set<Element> foreign = new HashSet<>();
        final BitSet seen = new BitSet(this.objects.size());
        final BitSet seenSets = new BitSet();
        final Deque<Integer> todo = new ArrayDeque<>();
        final IntConsumer enter = set -> {
            if (!seenSets.get(set)) {
                seenSets.set(set);
                for (final int object : Objects.requireNonNull(this.members.get(set))) {
                    if (!seen.get(object)) {
                        seen.set(object);
                        todo.push(object);
                    }
                }
            }
        };
        sets.forEach(enter::accept);
        final Map<String, Boolean> isDeclared = new HashMap<>();
        while (!todo.isEmpty()) {
            final int object = todo.pop();
            final String type = this.objects.type(object);
            if (isDeclared.computeIfAbsent(type, one -> this.classes.isBelow(one, declared))) {
                continue;
            }
            if (this.isPart(object)) {
                this.eachInside(object, enter);
            } else if (!type.equals("null")) {
                foreign.add(new Element(type, this.objects.kind(object)));
            }
        }
        return foreign;
    }

    /** The words by which an element with exactly its class was made. */
    static final List<String> EXACT = List.of("new", "constant");
}
