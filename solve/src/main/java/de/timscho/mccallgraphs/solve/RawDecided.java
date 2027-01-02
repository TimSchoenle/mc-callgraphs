package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.plugin.reflection.ProxyPlaces;
import pascal.taie.analysis.pta.plugin.util.Decisions;
import pascal.taie.analysis.pta.plugin.util.LeftOut;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.JMethod;

/**
 * What plug-ins decided once for a place or for the whole solve and keep only in their results ({@code decided.txt.gz}). Rows {@code kind, place, answer}; the place is
 * {@code <method>[<statement@index>]}, or {@code -} for the whole solve. A kind whose plug-in was off has the one row {@code <kind>, -, off}.
 * A row {@code rows, -, <kind>=<number>} says for each kind that was looked at how many rows it has, also 0. A kind without such a row was not stored: that is not "none".
 * <p>
 * A row {@code left-out} says what a rule of the solver refused at a place: {@code <rule>=<number>: <name> | <name> | <name>}, the number of different things and the first of their names in the
 * order of their texts. The place is the call, or {@code <method>[v<variable>]} for a parameter that did not get them. A statement the solver added, without a number of its own,
 * is {@code <method>[-1.<n>]} or {@code <method>[-1@<index>.<n>]}, counted from 1 in the method. The rule is the option's name, or one of the rules that are always on.
 */
final class RawDecided {
    /** The key of {@code ServiceLoaderModel}'s result; its constant is not public. */
    private static final String LEFT_OUT = "service-loader-left-out-providers";

    /** The kinds one plug-in decides together: where one of them stands, the others were looked at, too. */
    private static final List<List<String>> TOGETHER = List.of(
            List.of("held-target", "held-by", "held-stopped", "held-stop-left-out"),
            List.of("method-not-opened", "methods-all-opened", "methods-shape-opened"),
            List.of("field-not-opened", "fields-all-opened"));

    private RawDecided() {}

    private static void proxies(
            final @Nullable ProxyPlaces proxies, final List<String> rows, final Map<String, Integer> found) {
        if (proxies == null) {
            rows.add("proxy\t-\toff");
        } else {
            found.put("proxy-class", proxies.classes().size());
            found.put(
                    "proxy-method",
                    proxies.classes().stream()
                            .mapToInt(made -> made.methods().size())
                            .sum());
            for (final ProxyPlaces.Kind kind : ProxyPlaces.Kind.values()) {
                found.put("proxy-" + kind.name().toLowerCase(Locale.ROOT), (int) proxies.rows().stream()
                        .filter(row -> row.kind() == kind)
                        .count());
            }
            for (final ProxyPlaces.ProxyClass made : proxies.classes()) {
                rows.add("proxy-class\t-\t" + made.type().getName() + " implements "
                        + made.interfaces().stream().map(Object::toString).collect(Collectors.joining(",")));
                made.methods()
                        .forEach((field, method) -> rows.add(
                                "proxy-method\t-\t" + field.getDeclaringClass().getName() + "#" + field.getName()
                                        + " is " + CallGraphDump.key(method)));
            }
            proxies.rows()
                    .forEach(row -> rows.add("proxy-" + row.kind().name().toLowerCase(Locale.ROOT) + "\t"
                            + place(row.place()) + "\t" + row.detail()));
        }
    }

    static void providers(
            final @Nullable Set<String> leftOut, final List<String> rows, final Map<String, Integer> found) {
        if (leftOut == null) {
            rows.add("provider-left-out\t-\toff");
        } else {
            found.put("provider-left-out", leftOut.size());
            leftOut.forEach(name -> rows.add("provider-left-out\t-\t" + name));
        }
    }

    private static void handles(
            final @Nullable VarHandleSites handles, final List<String> rows, final Map<String, Integer> found) {
        if (handles == null) {
            rows.add("handle\t-\toff");
        } else {
            found.put(
                    "handle-field",
                    handles.resolved().values().stream().mapToInt(Set::size).sum());
            found.put("handle-unresolved", handles.unresolved().size());
            found.put("handle-serial-fields", handles.serial().size());
            found.put("handle-in-closed-member", handles.encapsulated().size());
            handles.resolved()
                    .forEach((site, fields) ->
                            fields.forEach(field -> rows.add("handle-field\t" + place(site) + "\t" + field)));
            sites("handle-unresolved", handles.unresolved(), rows);
            sites("handle-serial-fields", handles.serial(), rows);
            sites("handle-in-closed-member", handles.encapsulated(), rows);
        }
    }

    static void upcalls(
            final @Nullable Set<String> refused, final List<String> rows, final Map<String, Integer> found) {
        if (refused == null) {
            rows.add("upcall\t-\toff");
        } else {
            found.put("upcall-refused", refused.size());
            refused.forEach(text -> rows.add("upcall-refused\t-\t" + text));
        }
    }

    /** What the reflection and function plug-ins of the fork decided; one that ran and decided nothing has the answer "none". */
    private static void decisions(
            final @Nullable Set<Decisions.Decision> decisions,
            final RawPlaces places,
            final List<String> rows,
            final Map<String, Integer> found) {
        if (decisions == null) {
            rows.add("decisions\t-\toff");
        } else {
            decisions.forEach(one ->
                    found.merge(one.kind(), one.equals(Decisions.Decision.none(one.kind())) ? 0 : 1, Integer::sum));
            TOGETHER.stream()
                    .filter(kinds -> kinds.stream().anyMatch(found::containsKey))
                    .forEach(kinds -> kinds.forEach(kind -> found.putIfAbsent(kind, 0)));
            decisions.forEach(one -> rows.add(one.kind() + "\t" + (one.place() == null ? "-" : place(one.place()))
                    + "\t" + one.answer()
                    + (one.context() == null ? "" : " in " + places.contextIds().getOrDefault(one.context(), -1))));
        }
    }

    /** The faults found: a kind of which the rows are fewer than the decisions they were made of. */
    static List<String> write(final Path directory, final RawPlaces places, final Map<String, Long> counts)
            throws IOException {
        final WriterStep step = WriterStep.begin("decided calls");
        final var result = places.solver().getResult();
        final List<String> rows = new ArrayList<>();
        final Map<String, Integer> found =
                new TreeMap<>(); // by kind: the size of what the plug-in holds, not of the rows
        proxies(result.hasResult(ProxyPlaces.KEY) ? result.getResult(ProxyPlaces.KEY) : null, rows, found);
        providers(result.hasResult(LEFT_OUT) ? result.getResult(LEFT_OUT) : null, rows, found);
        handles(result.hasResult(VarHandleSites.KEY) ? result.getResult(VarHandleSites.KEY) : null, rows, found);
        upcalls(result.hasResult(UpcallPlugin.REFUSED) ? result.getResult(UpcallPlugin.REFUSED) : null, rows, found);
        decisions(result.hasResult(Decisions.KEY) ? result.getResult(Decisions.KEY) : null, places, rows, found);
        leftOut(
                result.hasResult(LeftOut.KEY)
                        ? result.<LeftOut>getResult(LeftOut.KEY).rows()
                        : null,
                ClientSideFold.lastLosses(),
                rows,
                found);
        // one decision may be told by several statements of one generated body
        // the calls whose result a rule of the fork answers itself: what the body returns stays out
        final List<Edge<CSCallSite, CSMethod>> held = places.solver()
                .getCallGraph()
                .edges()
                .filter(edge -> edge.getKind() != CallKind.OTHER)
                .filter(edge -> edge.getCallSite().getCallSite().getResult() != null)
                .filter(edge -> places.solver()
                        .holdsReturn(edge.getCallSite(), edge.getCallee().getMethod()))
                .toList();
        held.forEach(
                edge -> rows.add("return-held-back\t" + place(edge.getCallSite().getCallSite()) + "\t"
                        + CallGraphDump.key(edge.getCallee().getMethod()) + " in "
                        + places.contextIds().getOrDefault(edge.getCallSite().getContext(), -1)));
        found.put("return-held-back", held.size());
        final List<String> faults = new ArrayList<>();
        final Map<String, Integer> made = perKind(rows);
        if (!made.equals(perKind(found))) {
            faults.add("the decisions by kind are " + found + ", and their rows " + made);
        }
        final List<String> written =
                rows.stream().map(row -> row.replaceAll("[\\r\\n]+", " ")).toList();
        final List<String> texts = written.stream().distinct().toList();
        joined(written, faults).forEach((kind, number) -> counts.put("decided-joined-" + kind, (long) number));
        final Map<String, Integer> kept = perKind(texts);
        final List<String> sorted = Stream.concat(
                        texts.stream(),
                        found.keySet().stream().map(kind -> "rows\t-\t" + kind + "=" + kept.getOrDefault(kind, 0)))
                .sorted(CallGraphText.BYTE_ORDER)
                .toList();
        RawFacts2.lines(directory, "decided", sorted);
        counts.put("decided-rows", (long) sorted.size());
        step.end();
        return faults;
    }

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    /** The digits of the largest int: shorter numbers are filled up to it, so that texts sort by their numbers. */
    private static final int LONGEST_NUMBER = 10;

    /** How much of a row a fault names: a row may be over a million letters long. */
    private static final int LONGEST_FAULT = 400;

    /** The rows {@code left-out}: what rules and premises refused in the solve ({@code null} if the solver has no recorder of them), and what the premises took out of the client jar before it. */
    static void leftOut(
            final @Nullable List<LeftOut.Row> refused,
            final List<FoldLoss> folded,
            final List<String> rows,
            final Map<String, Integer> found) {
        if (refused == null) {
            rows.add("left-out\t-\toff");
            return;
        }
        found.put("left-out", refused.size() + folded.size());
        final Map<Stmt, Integer> added = addedStatements(refused);
        refused.forEach(row -> rows.add(leftOut(placeOf(row, added), row.rule(), row.number(), row.names())));
        folded.forEach(loss ->
                rows.add(leftOut(loss.method(), loss.rule(), loss.names().size(), loss.names())));
    }

    /** One row; if it does not name all, it says how many of the first names it has. */
    private static String leftOut(final String place, final String rule, final int number, final List<String> names) {
        return "left-out\t" + place + "\t" + rule + "=" + number
                + (names.size() < number ? " first " + names.size() : "") + ": " + String.join(" | ", names);
    }

    /**
     * The statements of the rows that the solver or a plugin added and that have no number of their own (the store of a modelled {@code System.arraycopy}), with a running number
     * from 1 in each method. Their variables carry a counter of the whole run, which differs from run to run but grows in the order of the method's calls; so the order by these names is the same
     * in every run with the same rows.
     */
    private static Map<Stmt, Integer> addedStatements(final List<LeftOut.Row> refused) {
        final Map<JMethod, Map<Stmt, String>> named = new HashMap<>();
        for (final LeftOut.Row row : refused) {
            final Stmt stmt = row.stmt();
            if (stmt != null && stmt.getIndex() < 0) {
                named.computeIfAbsent(row.method(), method -> new IdentityHashMap<>())
                        .computeIfAbsent(
                                stmt,
                                one -> DIGITS.matcher(one.toString())
                                        .replaceAll(number -> "0"
                                                        .repeat(Math.max(
                                                                0,
                                                                LONGEST_NUMBER
                                                                        - number.group()
                                                                                .length()))
                                                + number.group()));
            }
        }
        final IdentityHashMap<Stmt, Integer> numbers = new IdentityHashMap<>();
        named.values().forEach(texts -> {
            int number = 0;
            for (final Map.Entry<Stmt, String> entry : texts.entrySet().stream()
                    .sorted(Map.Entry.comparingByValue())
                    .toList()) {
                numbers.put(entry.getKey(), ++number);
            }
        });
        return numbers;
    }

    private static String placeOf(final LeftOut.Row row, final Map<Stmt, Integer> added) {
        final JMethod method = row.method();
        final Stmt stmt = row.stmt();
        if (stmt != null) {
            final Integer number = added.get(stmt);
            return CallGraphDump.key(method) + "[" + RawFacts2.place(method, stmt)
                    + (number == null ? "" : "." + number) + "]";
        }
        final Var parameter = row.param() == LeftOut.THIS
                ? Objects.requireNonNull(method.getIR().getThis(), "an instance method")
                : method.getIR().getParam(row.param());
        return CallGraphDump.key(method) + "[v" + parameter.getIndex() + "]";
    }

    /**
     * How many equal rows were joined, by kind. One decision of a plugin may be told by several statements of one generated body, so its rows may be equal. Two equal rows {@code left-out} stand
     * for two places with one name: a fault, with which a reader refuses the facts.
     */
    static Map<String, Integer> joined(final List<String> written, final List<String> faults) {
        final Set<String> seen = new HashSet<>();
        final Map<String, Integer> joined = new TreeMap<>();
        for (final String row : written) {
            if (!seen.add(row)) {
                final String kind = row.substring(0, row.indexOf('\t'));
                joined.merge(kind, 1, Integer::sum);
                if (kind.equals("left-out")) {
                    faults.add("two places of the rows left-out have one name: "
                            + row.substring(0, Math.min(row.length(), LONGEST_FAULT)));
                }
            }
        }
        return joined;
    }

    /** How many rows each kind has; a kind that was off or that has none is left out. */
    private static Map<String, Integer> perKind(final List<String> rows) {
        final Map<String, Integer> number = new TreeMap<>();
        rows.stream()
                .filter(row -> !row.endsWith("\t-\toff") && !row.endsWith("\t-\tnone"))
                .forEach(row -> number.merge(row.substring(0, row.indexOf('\t')), 1, Integer::sum));
        return number;
    }

    private static Map<String, Integer> perKind(final Map<String, Integer> found) {
        final Map<String, Integer> number = new TreeMap<>(found);
        number.values().removeIf(one -> one == 0);
        return number;
    }

    private static void sites(final String kind, final Collection<Invoke> sites, final List<String> rows) {
        sites.forEach(site -> rows.add(kind + "\t" + place(site) + "\t-"));
    }

    private static String place(final Invoke site) {
        return CallGraphDump.key(site.getContainer()) + "[" + RawFacts2.place(site.getContainer(), site) + "]";
    }
}
