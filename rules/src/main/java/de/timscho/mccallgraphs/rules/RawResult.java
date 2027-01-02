package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The files of a finished result, as the solver wrote them. What several rules ask for is read once and kept; the large
 * files of sets and flows are gone through for each question.
 */
final class RawResult {
    private final Path folder;
    private @Nullable Code code;
    private @Nullable ClassTable classes;
    private @Nullable Map<String, String> methods;
    private @Nullable Graph graph;
    private @Nullable Marks marks;
    private @Nullable ObjectTypes objects;
    private @Nullable List<String> fields;

    RawResult(final Path folder) {
        this.folder = folder;
    }

    Rows rows(final String name) throws IOException {
        return Rows.open(this.folder.resolve(name + ".txt.gz"));
    }

    private Numbers numbers(final String name) throws IOException {
        return Numbers.open(this.folder.resolve(name + ".bin.gz"));
    }

    /** The first row of the code: {@code # raw <format> code <run>}. */
    List<String> head() throws IOException {
        try (Rows rows = this.rows("code")) {
            return rows.head();
        }
    }

    Code code() throws IOException {
        Code known = this.code;
        if (known == null) {
            known = Code.read(this.folder);
            this.code = known;
        }
        return known;
    }

    ClassTable classes() throws IOException {
        ClassTable known = this.classes;
        if (known == null) {
            try (Rows rows = this.rows("classes")) {
                known = ClassTable.read(rows);
            }
            this.classes = known;
        }
        return known;
    }

    /** Each method with the word that says whether the solve reached it, in the order of the file. */
    Map<String, String> methods() throws IOException {
        Map<String, String> known = this.methods;
        if (known == null) {
            known = new LinkedHashMap<>();
            try (Rows rows = this.rows("methods")) {
                while (rows.next()) {
                    final String[] cells = rows.row().split("\t", 3);
                    if (known.put(cells[0], cells[1]) != null) {
                        throw new IOException("the list of methods has one twice");
                    }
                }
            }
            this.methods = known;
        }
        return known;
    }

    Graph graph() throws IOException {
        Graph known = this.graph;
        if (known == null) {
            try (Numbers in = this.numbers("calls")) {
                known = Graph.read(in, new ArrayList<>(this.methods().keySet()));
            }
            this.graph = known;
        }
        return known;
    }

    Marks marks() throws IOException {
        Marks known = this.marks;
        if (known == null) {
            try (Rows rows = this.rows("open")) {
                known = Marks.read(rows);
            }
            this.marks = known;
        }
        return known;
    }

    ObjectTypes objects() throws IOException {
        ObjectTypes known = this.objects;
        if (known == null) {
            try (Rows rows = this.rows("objects")) {
                known = ObjectTypes.read(rows);
            }
            this.objects = known;
        }
        return known;
    }

    /** The fields {@code a/b/C#f:I}; a statement names a field by its place here. */
    List<String> fields() throws IOException {
        List<String> known = this.fields;
        if (known == null) {
            known = new ArrayList<>();
            try (Rows rows = this.rows("fields")) {
                while (rows.next()) {
                    known.add(rows.row().split(" ", 2)[0]);
                }
            }
            this.fields = known;
        }
        return known;
    }

    /** The methods that run without a call that the graph has. */
    Set<String> starts() throws IOException {
        final Set<String> starts = new HashSet<>();
        try (Rows rows = this.rows("starts")) {
            while (rows.next()) {
                starts.add(rows.row().split("\t", 2)[0]);
            }
        }
        return starts;
    }

    /** The sets that these variables hold in some context, each with the variables that hold it. */
    Map<Integer, Set<Place>> setsOf(final Set<Place> asked) throws IOException {
        final Map<Integer, Set<Place>> found = new HashMap<>();
        try (Numbers in = this.numbers("variables")) {
            for (int left = in.number(); left > 0; left--) {
                final String method = in.text();
                for (int variables = in.number(); variables > 0; variables--) {
                    final Place place = new Place(method, in.number() - 1);
                    final boolean isAsked = asked.contains(place);
                    for (int contexts = in.number(); contexts > 0; contexts--) {
                        in.number();
                        final int set = in.number();
                        if (isAsked) {
                            found.computeIfAbsent(set, _ -> new HashSet<>()).add(place);
                        }
                    }
                }
            }
            in.requireEnd();
        }
        return found;
    }

    /** The members of these sets. The file is some hundred megabytes when unpacked, so only they are kept. */
    Map<Integer, int[]> members(final Set<Integer> asked) throws IOException {
        final BitSet wanted = new BitSet();
        asked.forEach(wanted::set);
        final Map<Integer, int[]> found = new HashMap<>();
        try (Numbers in = this.numbers("sets")) {
            for (int set = 0; !in.isAtEnd(); set++) {
                final int size = in.number();
                final int[] members = new int[wanted.get(set) ? size : 0];
                int member = 0;
                for (int i = 0; i < size; i++) {
                    member += in.number();
                    if (i < members.length) {
                        members[i] = member;
                    }
                }
                if (wanted.get(set)) {
                    found.put(set, members);
                }
            }
        }
        if (found.size() != wanted.cardinality()) {
            throw new IOException(wanted.cardinality() + " sets were asked for, and the file has " + found.size());
        }
        return found;
    }

    /** What stands in fields of objects, then in elements of arrays: each time the set that is held. */
    void heap(final HeldInField inFields, final HeldInArray inArrays) throws IOException {
        try (Numbers in = this.numbers("heap")) {
            for (int left = in.number(); left > 0; left--) {
                inFields.accept(in.number(), in.number(), in.number());
            }
            for (int left = in.number(); left > 0; left--) {
                in.number(); // a static field
                in.number();
            }
            for (int left = in.number(); left > 0; left--) {
                inArrays.accept(in.number(), in.number());
            }
            in.requireEnd();
        }
    }

    /** Takes a field, the object that has it and the set the field holds. */
    @FunctionalInterface
    interface HeldInField {
        void accept(int field, int object, int set);
    }

    /** Takes an array and the set its elements hold. */
    @FunctionalInterface
    interface HeldInArray {
        void accept(int array, int set);
    }
}
