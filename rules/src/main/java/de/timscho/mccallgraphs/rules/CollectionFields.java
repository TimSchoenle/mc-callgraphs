package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Whether a field with a collection can hold anything but what it declares, answered from the stored code. The sets of
 * the solve are too wide for it: they put the elements of many collections together.
 */
final class CollectionFields {
    private static final Pattern GSON_READS =
            Pattern.compile("^com/google/gson/internal/bind/ReflectiveTypeAdapterFactory\\$[0-9]+#readIntoField\\(");

    private CollectionFields() {}

    /**
     * What is known of the fields.
     *
     * @param settled for each field whether it holds only what it declares
     * @param limits what was not asked
     * @param notes what the answers rest on
     */
    record Answer(Map<String, Boolean> settled, List<String> limits, List<String> notes) {}

    /** Collects what is said on the way. */
    static final class Log {
        private final List<String> limits = new ArrayList<>();
        private final List<String> notes = new ArrayList<>();

        void limit(final String text) {
            this.limits.add(text);
            this.notes.add("LIMIT " + text);
        }

        void note(final String text) {
            this.notes.add(text);
        }
    }

    /** Whether the method is the one by which Gson writes what it has read into a field, in the type it declares. */
    static boolean isGsonReading(final String method) {
        return GSON_READS.matcher(method).find();
    }

    static Answer ask(final RawResult raw, final ClassFiles files, final Map<String, Set<String>> declared)
            throws IOException {
        final StoredProgram program = StoredProgram.read(raw, files);
        final Log log = new Log();
        final Map<String, Set<String>> writers = FieldWriters.find(raw, declared.keySet());
        final Map<String, Set<String>> others = OtherWrites.find(raw, program, declared.keySet(), log);
        final Map<String, Boolean> settled = new HashMap<>();
        for (final Map.Entry<String, Set<String>> one : new TreeMap<>(declared).entrySet()) {
            final String field = one.getKey();
            final CollectionQuestion question = new CollectionQuestion(program, one.getValue());
            final Set<String> problems = new TreeSet<>(question.ask(field));
            boolean isRead = false;
            for (final String writer : writers.getOrDefault(field, Set.of())) {
                if (isGsonReading(writer)) {
                    isRead = true;
                } else {
                    problems.add("written by " + writer.split("\\(", 2)[0]);
                }
            }
            others.getOrDefault(field, Set.of()).forEach(place -> problems.add("may be written by " + place));
            settled.put(field, problems.isEmpty());
            log.note((problems.isEmpty() ? "settled " : "OPEN    ") + field.substring(0, field.indexOf(':')) + " <"
                    + String.join(", ", new TreeSet<>(one.getValue())) + ">: "
                    + question.facts().size() + " places" + (isRead ? ", and Gson reads it as declared" : ""));
            problems.forEach(problem -> log.note("        OPEN " + problem));
            question.facts().forEach(fact -> log.note("          " + fact));
        }
        return new Answer(settled, log.limits, log.notes);
    }
}
