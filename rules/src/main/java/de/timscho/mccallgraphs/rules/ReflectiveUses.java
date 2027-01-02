package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Calls by which Gson could be told to write without a call in the code. They are named for a person to look at. */
final class ReflectiveUses {
    private static final String INVOKE = "java.lang.reflect.Method#invoke";
    private static final Pattern LOOK_UP = Pattern.compile("java\\.lang\\.Class#get(Declared)?Method");
    private static final Pattern MAKERS = Pattern.compile("java\\.lang\\.invoke\\.MethodHandles\\$Lookup"
            + "#(findVirtual|findSpecial|bind|unreflect|unreflectSpecial)");

    private final RawResult raw;
    private final GsonCalls gson;
    private final Set<String> names;
    private final List<String> named = new ArrayList<>();

    /** The places of the calls of Method#invoke that could run a method with one of the names, by its receiver. */
    private final Map<Place, List<String>> invokes = new TreeMap<>();

    /** What a variable holds, as far as it matters here. */
    private record Held(boolean isSome, boolean isOfWriter, boolean isUnknown) {
        private static final Held NOTHING = new Held(false, false, false);
    }

    private ReflectiveUses(final RawResult raw, final GsonCalls gson) {
        this.raw = raw;
        this.gson = gson;
        this.names = gson.names();
    }

    /** What a person must look at. */
    static List<String> named(final RawResult raw, final GsonCalls gson) throws IOException {
        final ReflectiveUses uses = new ReflectiveUses(raw, gson);
        uses.edges();
        uses.starts();
        final Code code = raw.code();
        for (int i = 0; i < code.size(); i++) {
            final Set<String> open = new HashSet<>();
            for (final List<String> mark : raw.marks().of(code.key(i)).calls()) {
                if (!mark.get(2).startsWith("into-")) { // with into- the edge is there, only the body behind is not
                    open.add(mark.getFirst());
                }
            }
            if (!open.isEmpty()) {
                uses.calls(code.body(i), open);
            }
        }
        uses.receivers();
        return uses.named;
    }

    private void edges() throws IOException {
        final Graph graph = this.raw.graph();
        this.gson
                .entries()
                .forEach((_, entries) -> entries.stream()
                        .filter(one -> !one.isRegular() && !one.kind().equals(GsonCalls.LAMBDA))
                        .forEach(one -> this.named.add("edge: " + graph.key(one.caller()))));
    }

    private void starts() throws IOException {
        final Graph graph = this.raw.graph();
        final Set<String> starts = this.raw.starts();
        this.gson.writers().stream()
                .map(graph::key)
                .filter(one -> starts.contains(one) && !one.contains("#<clinit>"))
                .sorted()
                .forEach(one -> this.named.add("start: " + one));
    }

    private void calls(final Body body, final Set<String> open) {
        for (final Row call : body.calls()) {
            if (!open.contains(call.place())) {
                continue;
            }
            final String place = body.key() + "[" + call.place() + "]";
            final Matcher maker = MAKERS.matcher(call.cell(6));
            if (call.cell(6).equals(INVOKE)) {
                if (this.canBeWriter(names(body, call.cell(4), Set.of()))) {
                    this.invokes
                            .computeIfAbsent(
                                    Place.of(body.key(), call.arguments().getFirst()), _ -> new ArrayList<>())
                            .add(place);
                }
            } else if (maker.matches()) {
                final Set<String> found = maker.group(1).startsWith("unreflect")
                        ? names(body, call.arguments().getFirst(), Set.of())
                        : texts(body, call.arguments().get(1));
                if (this.canBeWriter(found)) {
                    this.named.add("handle: " + place + " " + maker.group(1));
                }
            }
        }
    }

    private boolean canBeWriter(final @Nullable Set<String> found) {
        return found == null || found.stream().anyMatch(this.names::contains);
    }

    /** The names by which the member in this variable was looked up; null if they are not all fixed texts. */
    private static @Nullable Set<String> names(final Body body, final String variable, final Set<String> seen) {
        if (seen.contains(variable)) {
            return Set.of();
        }
        final Set<String> now = new HashSet<>(seen);
        now.add(variable);
        final Set<String> found = new HashSet<>();
        for (final Row row : body.made(variable)) {
            final Set<String> one;
            if (row.is("=K")) {
                one = names(body, row.cell(4), now);
            } else if (row.isCall() && LOOK_UP.matcher(row.cell(6)).matches()) {
                one = texts(body, row.arguments().getFirst());
            } else if (row.is("LBCVIN")) {
                one = null;
            } else {
                continue;
            }
            if (one == null) {
                return null;
            }
            found.addAll(one);
        }
        return found.isEmpty() ? null : found;
    }

    /** The fixed texts in this variable; null if it can hold anything else. */
    private static @Nullable Set<String> texts(final Body body, final String variable) {
        final List<Row> made = body.made(variable);
        if (made.isEmpty() || !made.stream().allMatch(Row::isText)) {
            return null;
        }
        final Set<String> texts = new HashSet<>();
        for (final Row row : made) {
            texts.add(row.cell(4).replaceAll("^\"+|\"+$", ""));
        }
        return texts;
    }

    /** Names the calls of Method#invoke whose receiver can be an object of Gson that writes, or is not known. */
    private void receivers() throws IOException {
        final Map<Place, Held> held = this.held();
        final boolean hasStatic = this.gson.ofValues().stream().anyMatch(this::isStatic);
        for (final Map.Entry<Place, List<String>> one : this.invokes.entrySet()) {
            final Held found = held.getOrDefault(one.getKey(), Held.NOTHING);
            final boolean isNull = this.raw
                    .marks()
                    .isNull(one.getKey().method(), Integer.toString(one.getKey().variable()));
            final boolean isHarmless = isNull ? !hasStatic : found.isSome && !found.isUnknown;
            if (found.isOfWriter || !isHarmless) {
                one.getValue().forEach(place -> this.named.add("invoke: " + place));
            }
        }
    }

    private boolean isStatic(final String method) {
        try {
            final Body body = this.raw.code().find(method);
            return body != null && body.isStatic();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Map<Place, Held> held() throws IOException {
        final Graph graph = this.raw.graph();
        final Set<String> writers = new HashSet<>();
        for (final int method : this.gson.writers()) {
            writers.add(graph.key(method).substring(0, graph.key(method).indexOf('#')));
        }
        final ObjectTypes objects = this.raw.objects();
        final ClassTable classes = this.raw.classes();
        final Map<Integer, Set<Place>> sets = this.raw.setsOf(this.invokes.keySet());
        final Map<Place, Held> held = new HashMap<>();
        this.raw.members(sets.keySet()).forEach((set, members) -> {
            boolean isOfWriter = false;
            for (final int object : members) {
                isOfWriter |= classes.isBelow(objects.type(object), writers);
            }
            final Held now = new Held(members.length > 0, isOfWriter, members.length == 0);
            for (final Place place : Objects.requireNonNull(sets.get(set))) {
                held.merge(
                        place,
                        now,
                        (one, other) -> new Held(
                                one.isSome || other.isSome,
                                one.isOfWriter || other.isOfWriter,
                                one.isUnknown || other.isUnknown));
            }
        });
        return held;
    }
}
