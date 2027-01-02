package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Places that may write a field past every statement: by Field#set, by Unsafe, by a VarHandle, or by a put that is run
 * by reflection. They are told by the object they work on, as far as the solve sees it.
 */
final class OtherWrites {
    private static final Pattern OBJECT_WRITES = Pattern.compile("(java/lang/reflect/Field#set"
            + "|Unsafe#(put(Reference|Object)\\w*|compareAnd(Set|Exchange)(Reference|Object)\\w*"
            + "|weakCompareAndSet(Reference|Object)\\w*|getAndSet(Reference|Object)\\w*))\\(");
    private static final Pattern HANDLE_READS = Pattern.compile("#get(Volatile|Opaque|Acquire)?\\(");
    private static final Pattern TOLD_FIELD = Pattern.compile("<([\\w.$]+): \\S+ (\\S+)>");
    private static final Pattern ARRAY = Pattern.compile(":\\[+L");
    private static final String STREAM = "java/io/ObjectStreamClass$FieldReflector#setObjFieldValues(";

    private final RawResult raw;
    private final StoredProgram program;
    private final ClassTable classes;
    private final Set<String> fields;
    private final CollectionFields.Log log;

    /** What a variable is that a place writes an object into. */
    private final Map<Place, String> asked = new HashMap<>();

    /** Those that write a field of an object, never an element of an array. */
    private final Set<Place> intoFields = new HashSet<>();

    /** Those of a handle whose field nobody knows. */
    private final Set<Place> unknown = new HashSet<>();

    private final Map<String, Set<String>> found = new TreeMap<>();
    private int unknownCalls;

    private OtherWrites(
            final RawResult raw,
            final StoredProgram program,
            final Set<String> fields,
            final CollectionFields.Log log) {
        this.raw = raw;
        this.program = program;
        this.classes = program.classes();
        this.fields = fields;
        this.log = log;
    }

    /** For each field the places that may write it. */
    static Map<String, Set<String>> find(
            final RawResult raw, final StoredProgram program, final Set<String> fields, final CollectionFields.Log log)
            throws IOException {
        final OtherWrites writes = new OtherWrites(raw, program, fields, log);
        writes.askObjectWrites();
        writes.askHandles();
        writes.byObjects();
        writes.byToldFields();
        writes.byReflectivePuts();
        return writes.found;
    }

    private void add(final String field, final String place) {
        this.found.computeIfAbsent(field, _ -> new HashSet<>()).add(place);
    }

    private void askObjectWrites() throws IOException {
        for (final StoredProgram.Use use : this.program.callsOf(
                tail -> OBJECT_WRITES.matcher("Unsafe" + tail).find() || tail.startsWith("#set("))) {
            if (OBJECT_WRITES.matcher(use.row().target()).find()) {
                final Place place =
                        Place.of(use.body().key(), use.row().arguments().getFirst());
                this.asked.put(place, use.body().name() + "[" + use.row().place() + "]");
                if (use.row().target().startsWith("java/lang/reflect/Field#")
                        || place.method().startsWith(STREAM)) {
                    this.intoFields.add(place);
                }
            }
        }
        if (this.asked.isEmpty()) {
            throw new IOException("no write by Field#set or Unsafe in this program, which cannot be");
        }
    }

    /** The calls of a VarHandle that work on an array or on nobody knows what. */
    private void askHandles() throws IOException {
        final Map<String, Set<String>> open = new TreeMap<>();
        this.raw
                .marks()
                .all()
                .forEach((method, marks) -> marks.calls().stream()
                        .filter(mark -> mark.get(2).equals("handle"))
                        .forEach(mark -> open.computeIfAbsent(method, _ -> new HashSet<>())
                                .add(mark.getFirst())));
        final Map<String, Set<String>> ofArrays = new TreeMap<>();
        for (final List<String> row : this.handleFields()) {
            if (row.get(2).equals("[]")) {
                final int end = row.get(1).lastIndexOf('[');
                ofArrays.computeIfAbsent(row.get(1).substring(0, end), _ -> new HashSet<>())
                        .add(row.get(1).substring(end + 1, row.get(1).length() - 1));
            }
        }
        open.forEach((method, places) -> this.askCalls(method, places, true));
        ofArrays.forEach((method, places) -> this.askCalls(method, places, false));
    }

    /** What the solver found out of handles: the place, then the field or {@code []}. */
    private List<List<String>> handleFields() throws IOException {
        final List<List<String>> told = new ArrayList<>();
        try (Rows rows = this.raw.rows("decided")) {
            while (rows.next()) {
                if (rows.data()[rows.from()] == 'h' && rows.row().startsWith("handle-field\t")) {
                    told.add(List.of(rows.row().split("\t", -1)));
                }
            }
        }
        return told;
    }

    private void askCalls(final String method, final Set<String> places, final boolean isUnknown) {
        final Body body = this.program.body(method);
        if (body == null) {
            return;
        }
        for (final Row call : body.calls()) {
            final String called = call.target();
            if (places.contains(call.place())
                    && called.startsWith("java/lang/invoke/VarHandle#")
                    && (isUnknown || !HANDLE_READS.matcher(called).find())) {
                final List<String> given = call.arguments();
                final Place place = Place.of(method, given.isEmpty() ? Row.NONE : given.getFirst());
                this.asked.put(place, body.name() + "[" + call.place() + "]");
                if (isUnknown) {
                    this.unknown.add(place);
                    this.unknownCalls++;
                }
            }
        }
    }

    private void byObjects() throws IOException {
        final Map<String, Set<String>> owners = new HashMap<>();
        for (final String field : this.fields) {
            for (final String owner : this.classes.subs(field.substring(0, field.indexOf('#')))) {
                owners.computeIfAbsent(owner, _ -> new TreeSet<>()).add(field);
            }
        }
        final Map<Integer, Set<Place>> sets = this.raw.setsOf(this.asked.keySet());
        final ObjectTypes objects = this.raw.objects();
        final Set<Integer> arrays = this.arraysInside();
        final Map<String, Integer> passed = new TreeMap<>();
        final Set<Place> seen = new HashSet<>();
        final Set<Place> reach = new HashSet<>();
        this.raw.members(sets.keySet()).forEach((set, members) -> {
            final Set<String> hit = new HashSet<>();
            boolean hasArray = false;
            for (final int object : members) {
                hasArray |= arrays.contains(object);
                hit.add(objects.type(object));
            }
            hit.retainAll(owners.keySet());
            for (final Place place : Objects.requireNonNull(sets.get(set))) {
                seen.add(place);
                if (hasArray && !this.intoFields.contains(place)) {
                    reach.add(place);
                }
                hit.forEach(owner -> this.byObject(place, owner, owners.getOrDefault(owner, Set.of()), passed));
            }
        });
        this.tellReach(arrays.size(), seen, reach, passed);
    }

    private void byObject(
            final Place place, final String owner, final Set<String> ofOwner, final Map<String, Integer> passed) {
        final String where = Objects.requireNonNull(this.asked.get(place));
        if (CollectionFields.isGsonReading(place.method())) {
            passed.merge("Gson reading a field as declared", 1, Integer::sum);
        } else if (place.method().startsWith(STREAM)
                && !this.classes.supers(owner).contains("java/io/Serializable")) {
            passed.merge(
                    where + ", but the owner is not Serializable, so the stream writes no field of it",
                    1,
                    Integer::sum);
        } else {
            ofOwner.forEach(field -> this.add(field, where));
        }
    }

    private void tellReach(
            final int arrays, final Set<Place> seen, final Set<Place> reach, final Map<String, Integer> passed) {
        // a collection that writes its own array this way does it for a put, and the puts are followed
        final Set<Place> others = new TreeSet<>(reach);
        others.removeIf(place -> this.classes.isCollection(
                place.method().substring(0, place.method().indexOf('#'))));
        for (final Place one : others) {
            this.log.limit(
                    "by the stored sets this write could reach the array inside a list, set or map; not shown and"
                            + " not ruled out: " + this.asked.get(one));
        }
        final Set<Place> isSeen = new HashSet<>(this.unknown);
        isSeen.retainAll(seen);
        final Set<Place> canReach = new HashSet<>(this.unknown);
        canReach.retainAll(reach);
        this.log.limit("handles whose field is not known: " + this.unknownCalls
                + " calls; the object they work on is known for " + isSeen.size()
                + ", it can be the array inside a list, set or map for " + canReach.size());
        final Set<Place> notSeen = new TreeSet<>(this.unknown);
        notSeen.removeAll(seen);
        notSeen.forEach(one -> this.log.limit("handle, field and object not known: " + this.asked.get(one)));
        this.log.limit("native code is not asked: a native method that gets such a list, or the array inside it, could"
                + " write into it");
        this.log.note(this.asked.size()
                + " places write an object by Field#set, Unsafe or a handle of an array, or by a"
                + " handle not known; " + arrays + " arrays stand inside collections, " + (reach.size() - others.size())
                + " places of collections write their own, " + others.size() + " others can reach one; not counted: "
                + passed);
    }

    /** The arrays in a field of a collection class that one of the asked fields can be made of. */
    private Set<Integer> arraysInside() throws IOException {
        final Set<Integer> inside = this.arrayFields();
        final Set<Integer> held = new HashSet<>();
        this.raw.heap(
                (field, _, set) -> {
                    if (inside.contains(field)) {
                        held.add(set);
                    }
                },
                (_, _) -> {
                    // an element of an array is no array inside a collection
                });
        final ObjectTypes objects = this.raw.objects();
        final Set<Integer> arrays = new HashSet<>();
        for (final int[] members : this.raw.members(held).values()) {
            for (final int object : members) {
                if (objects.type(object).endsWith("[]")) {
                    arrays.add(object);
                }
            }
        }
        if (arrays.isEmpty()) {
            throw new IOException("no array stands in any collection, which cannot be");
        }
        return arrays;
    }

    /** The fields of collection classes that hold an array of objects, by their numbers. */
    private Set<Integer> arrayFields() throws IOException {
        final Set<Integer> inside = new HashSet<>();
        final List<String> all = this.raw.fields();
        for (int i = 0; i < all.size(); i++) {
            final String field = all.get(i);
            if (ARRAY.matcher(field).find()
                    && Library.CONTAINER.has(field)
                    && !field.contains("/concurrent/")
                    && this.classes.isCollection(field.substring(0, field.indexOf('#')))) {
                inside.add(i);
            }
        }
        return inside;
    }

    private void byToldFields() throws IOException {
        for (final List<String> row : this.handleFields()) {
            final Matcher told = TOLD_FIELD.matcher(row.get(2));
            if (told.matches()) {
                final String start = told.group(1).replace('.', '/') + "#" + told.group(2) + ":";
                for (final String field : this.fields) {
                    if (field.startsWith(start)) {
                        this.add(field, row.get(1).substring(0, row.get(1).indexOf('(')));
                    }
                }
            }
        }
    }

    /** Which collection such a put works on, nobody looks at; so one of them opens all fields. */
    private void byReflectivePuts() throws IOException {
        final Graph graph = this.raw.graph();
        final Map<Integer, Set<String>> puts = new HashMap<>();
        for (int set = 0; set < graph.sets(); set++) {
            final Set<String> bad = new TreeSet<>();
            graph.edges(set, (target, kind) -> {
                if (kind.equals("ReflectiveCallEdge") && this.isPut(graph.key(target))) {
                    bad.add(name(graph.key(target)));
                }
            });
            if (!bad.isEmpty()) {
                puts.put(set, bad);
            }
        }
        for (final int caller : graph.callers()) {
            for (final long call : graph.calls(caller)) {
                for (final String put : puts.getOrDefault(Graph.setOf(call), Collections.emptySet())) {
                    if (!this.classes.supers(put.substring(0, put.indexOf('#'))).contains("java/util/EnumSet")) {
                        this.fields.forEach(
                                field -> this.add(field, name(graph.key(caller)) + " by reflection: " + put));
                    }
                }
            }
        }
    }

    private boolean isPut(final String method) {
        final String name = name(method);
        return this.classes.isCollection(name.substring(0, name.indexOf('#')))
                && (Library.PUTS.has(name) || Library.PUTS_ALL.has(name) || Library.PUTS_BY_FUNCTION.has(name));
    }

    private static String name(final String method) {
        return method.substring(0, method.indexOf('('));
    }
}
