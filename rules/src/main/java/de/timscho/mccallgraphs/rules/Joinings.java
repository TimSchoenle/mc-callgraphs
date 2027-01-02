package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * What the code of a text joining or a type switch calls. The JVM makes that code when it first runs, so no class file
 * has it. Rows: {@code dynamic-known}, the place and the answer, or {@code dynamic-open} with the reason. Answers:
 *
 * <ul>
 *   <li>{@code nothing}: no code of a class that a program could replace; only texts and numbers, or labels that are
 *       classes and texts
 *   <li>{@code nothing, boxed <classes>}: the same; the final toString() of Integer and the like is asked
 *   <li>{@code toString <methods>}: a joining gets other objects, and these methods run
 *   <li>{@code values <method>}: a switch over constants asks the enum for them, which also starts that class
 * </ul>
 */
final class Joinings {
    static final String NAME = "joinings";

    private static final String JOINING = "joining";
    private static final String TYPE_SWITCH = "type switch";
    private static final Map<String, String> KINDS = Map.of(
            "java/lang/invoke/StringConcatFactory#makeConcatWithConstants", JOINING,
            "java/lang/invoke/StringConcatFactory#makeConcat", JOINING,
            "java/lang/runtime/SwitchBootstraps#typeSwitch", TYPE_SWITCH,
            "java/lang/runtime/SwitchBootstraps#enumSwitch", "enum switch");
    private static final String TEXT = "java.lang.String";
    private static final Set<String> BOXED = Set.of(
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Short",
            "java.lang.Byte",
            "java.lang.Character",
            "java.lang.Boolean",
            "java.lang.Float",
            "java.lang.Double");

    /** How an object came to be whose class is exactly the one that is stored. Any other could be of one below. */
    private static final Set<String> EXACT = Set.of("new", "constant", "merged", "ReflectiveObj");

    private static final String TO_STRING = "#toString()Ljava/lang/String;";

    private final RawResult raw;
    private final ClassTable classes;
    private final Marks marks;
    private final Set<String> withToString = new HashSet<>();

    /** What the variables hold that were asked for: the classes, each with how the object came to be. */
    private final Map<Place, Set<Held>> held = new HashMap<>();

    private record Site(String kind, String method, Row row) {

        String descriptor() {
            return this.row.cell(9);
        }

        List<String> constants() {
            return this.row.from(10);
        }
    }

    private record Held(String type, String kind) implements Comparable<Held> {

        @Override
        public int compareTo(final Held other) {
            final int byType = this.type.compareTo(other.type);
            return byType != 0 ? byType : this.kind.compareTo(other.kind);
        }
    }

    private record Answer(boolean isKnown, String text) {}

    private Joinings(final RawResult raw) throws IOException {
        this.raw = raw;
        this.classes = raw.classes();
        this.marks = raw.marks();
        for (final String method : raw.methods().keySet()) {
            if (method.endsWith(TO_STRING)) {
                this.withToString.add(method.substring(0, method.indexOf('#')));
            }
        }
    }

    static RuleAnswer answer(final RawResult raw) throws IOException {
        final Joinings rule = new Joinings(raw);
        final Map<String, Integer> others = new TreeMap<>();
        final List<Site> sites = rule.sites(others);
        final Set<Place> asked = new HashSet<>();
        for (final Site site : sites) {
            if (site.kind.equals(JOINING)) {
                rule.ask(site, asked);
            }
        }
        rule.hold(asked);
        final List<String> rows = new ArrayList<>();
        final List<String> named = new ArrayList<>();
        for (final Site site : sites) {
            final boolean isJoining = site.kind.equals(JOINING);
            final Answer answer = isJoining ? rule.joining(site, asked) : labels(site);
            final String row = (answer.isKnown ? "dynamic-known" : "dynamic-open") + "\t" + site.method + "["
                    + site.row.place() + "]\t" + answer.text;
            rows.add(row);
            if (isJoining && (!answer.isKnown || answer.text.startsWith("toString"))) {
                named.add(row);
            }
        }
        rows.sort(null);
        final List<String> notes = new ArrayList<>(List.of(
                "not looked at: " + others,
                asked.size() + " arguments answered by their sets; " + named.size() + " joinings named"));
        notes.addAll(named);
        return new RuleAnswer(NAME, named.isEmpty() ? RuleAnswer.DONE : RuleAnswer.NAMED, rows, notes);
    }

    private List<Site> sites(final Map<String, Integer> others) throws IOException {
        final Code code = this.raw.code();
        final List<Site> sites = new ArrayList<>();
        for (int i = 0; i < code.size(); i++) {
            if (code.has(i, " dynamic ")) {
                for (final Row row : code.body(i).calls()) {
                    if (row.isDynamic()) {
                        final String maker =
                                row.cell(7).substring(0, row.cell(7).indexOf('('));
                        final String kind = KINDS.get(maker);
                        if (kind != null) {
                            sites.add(new Site(kind, code.key(i), row));
                        } else if (!maker.startsWith("java/lang/invoke/LambdaMetafactory#")) {
                            others.merge(maker, 1, Integer::sum);
                        }
                    }
                }
            }
        }
        return sites;
    }

    /** Asks for the arguments of a joining whose declared class does not say which toString() runs. */
    private void ask(final Site site, final Set<Place> asked) throws IOException {
        final List<String> types = Types.parameters(site.descriptor());
        final List<String> variables = site.row.arguments();
        if (types.size() != variables.size()) {
            throw new IOException("a joining with " + variables.size() + " arguments for " + types.size());
        }
        for (int i = 0; i < types.size(); i++) {
            final String name = dotted(types.get(i));
            if (types.get(i).length() > 1 && !name.equals(TEXT) && !BOXED.contains(name)) {
                asked.add(Place.of(site.method, variables.get(i)));
            }
        }
    }

    private void hold(final Set<Place> asked) throws IOException {
        if (asked.isEmpty()) {
            return;
        }
        final ObjectTypes objects = this.raw.objects();
        final Map<Integer, Set<Place>> sets = this.raw.setsOf(asked);
        this.raw.members(sets.keySet()).forEach((set, members) -> {
            for (final Place place : sets.getOrDefault(set, Set.of())) {
                final Set<Held> types = this.held.computeIfAbsent(place, _ -> new TreeSet<>());
                for (final int object : members) {
                    types.add(new Held(objects.dotted(object), objects.plainKind(object)));
                }
            }
        });
    }

    private static String dotted(final String descriptor) {
        return descriptor.charAt(0) == 'L' ? Types.plain(descriptor).replace('/', '.') : descriptor;
    }

    private Answer joining(final Site site, final Set<Place> asked) {
        final List<String> strange = site.constants().stream()
                .filter(one -> !one.startsWith("text:") && !one.startsWith("constant:"))
                .toList();
        if (!strange.isEmpty()) {
            return new Answer(false, "a constant that is no text or number: " + String.join(" ", strange));
        }
        final Set<String> boxed = new TreeSet<>();
        final Set<String> called = new TreeSet<>();
        final List<String> unknown = new ArrayList<>();
        final List<String> types = Types.parameters(site.descriptor());
        for (int i = 0; i < types.size(); i++) {
            final String variable = site.row.arguments().get(i);
            final String name = dotted(types.get(i));
            if (!asked.contains(Place.of(site.method, variable))) {
                if (BOXED.contains(name)) {
                    boxed.add(name);
                }
            } else if (!this.marks.isNull(site.method, variable)) {
                this.argument(site.method, variable, name, boxed, called, unknown);
            }
        }
        return combined(boxed, called, unknown);
    }

    private static Answer combined(final Set<String> boxed, final Set<String> called, final List<String> unknown) {
        if (!unknown.isEmpty()) {
            if (!called.isEmpty()) {
                unknown.add("besides " + String.join(" ", called));
            }
            return new Answer(false, String.join("; ", unknown));
        }
        if (called.isEmpty()) {
            return new Answer(true, boxed.isEmpty() ? "nothing" : "nothing, boxed " + String.join(" ", boxed));
        }
        boxed.forEach(one -> called.add(one.replace('.', '/') + TO_STRING));
        return new Answer(true, "toString " + String.join(" ", called));
    }

    private void argument(
            final String method,
            final String variable,
            final String declared,
            final Set<String> boxed,
            final Set<String> called,
            final List<String> unknown) {
        final Set<Held> found = this.held.getOrDefault(Place.of(method, variable), Set.of());
        if (found.isEmpty()) {
            unknown.add("v" + variable + " of the type " + declared + " holds nothing");
        }
        for (final Held one : found) {
            if (BOXED.contains(one.type)) {
                boxed.add(one.type);
            } else if (!one.type.equals(TEXT) && !one.type.equals("null")) {
                final String target = this.toStringOf(one.type);
                if (target == null) {
                    unknown.add("v" + variable + " holds " + one.type + ", whose toString() is not found");
                } else {
                    called.add(target + (EXACT.contains(one.kind) ? "" : " or below"));
                }
            }
        }
    }

    /** The method that runs for an object of this class: its own or the nearest above. */
    private @Nullable String toStringOf(final String type) {
        String one = type.endsWith("]") ? "java/lang/Object" : type.replace('.', '/');
        while (!this.withToString.contains(one)) {
            final List<String> above = this.classes.above(one);
            if (above.isEmpty()) {
                return null;
            }
            one = above.getFirst();
        }
        return one + TO_STRING;
    }

    private static Answer labels(final Site site) {
        final boolean isTypeSwitch = site.kind.equals(TYPE_SWITCH);
        final List<String> strange = site.constants().stream()
                .filter(one -> !one.startsWith("text:") && !(isTypeSwitch && one.startsWith("class:")))
                .toList();
        if (!strange.isEmpty() || site.constants().isEmpty()) {
            return new Answer(
                    false,
                    "a label that may call something: "
                            + (strange.isEmpty() ? "none at all" : String.join(" ", strange)));
        }
        final Stream<String> first =
                Types.parameters(site.descriptor()).stream().limit(1);
        return new Answer(
                true,
                isTypeSwitch
                        ? "nothing"
                        : "values " + Types.plain(first.findFirst().orElseThrow()) + "#values()");
    }
}
