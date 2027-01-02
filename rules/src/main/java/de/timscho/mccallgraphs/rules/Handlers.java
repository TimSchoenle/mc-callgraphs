package de.timscho.mccallgraphs.rules;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The handlers of one method, and which exceptions of the JVM or of native code each of them gets. */
final class Handlers {
    private static final String NULL_POINTER = "NullPointerException";
    private static final String JAVA_LANG = "java.lang.";
    private static final Set<String> RUNTIME = Set.of("RuntimeException", "Exception", "Throwable");
    private static final Set<String> MACHINE = Set.of("VirtualMachineError", "Error", "Throwable");

    /** An exception of the JVM and the classes above it, all of them without their package. */
    private static final Map<String, Set<String>> ABOVE = Map.of(
            NULL_POINTER,
            RUNTIME,
            "ClassCastException",
            RUNTIME,
            "ArithmeticException",
            RUNTIME,
            "ArrayStoreException",
            RUNTIME,
            "NegativeArraySizeException",
            RUNTIME,
            "ArrayIndexOutOfBoundsException",
            Set.of("IndexOutOfBoundsException", "RuntimeException", "Exception", "Throwable"),
            "IllegalMonitorStateException",
            RUNTIME,
            "StackOverflowError",
            MACHINE,
            "OutOfMemoryError",
            MACHINE,
            "UnsatisfiedLinkError",
            Set.of("LinkageError", "Error", "Throwable"));

    /** What the start of a class can throw. */
    private static final Set<String> FROM_START =
            Set.of("StackOverflowError", "OutOfMemoryError", "UnsatisfiedLinkError");

    private static final Pattern WHOLE = Pattern.compile("(-?[0-9]+)L?");

    private final Body body;
    private final BitSet nulls;
    private final NativeThrows natives;
    private final Map<Integer, BitSet> ofCalls;
    private final Map<String, Character> numbers = new HashMap<>();
    private final Map<String, List<Row>> made = new HashMap<>();
    private final Set<String> entered = new HashSet<>();
    private final List<Handler> handlers = new ArrayList<>();

    /** What each handler gets, by its first statement. */
    private final Map<Integer, Set<String>> taken = new HashMap<>();

    private record Handler(int first, int end, int start, String type) {}

    private record Guarded(Row row, List<Handler> around) {}

    Handlers(final Body body, final BitSet nulls, final NativeThrows natives) {
        this.body = body;
        this.nulls = nulls;
        this.natives = natives;
        this.ofCalls = natives.ofCalls(body.key());
        for (final String number : body.numbers()) {
            this.numbers.put(number.substring(0, number.length() - 1), number.charAt(number.length() - 1));
        }
        for (final Row row : body.rows()) {
            if (row.kind() == 'H') {
                this.handlers.add(new Handler(row.number(1), row.number(2), row.number(3), row.cell(4)));
                continue;
            }
            if (!row.result().isEmpty() && !row.result().startsWith("-")) {
                this.made.computeIfAbsent(row.result(), _ -> new ArrayList<>()).add(row);
            }
            if (row.kind() == 'E' && row.cell(4).equals("enter")) {
                this.entered.add(row.cell(3));
            }
        }
    }

    /** The rows for the handlers that get something. */
    List<String> marks() {
        final List<Guarded> guarded = new ArrayList<>();
        for (final Row row : this.body.rows()) {
            if (row.kind() != 'H') {
                final int place = row.statement();
                final List<Handler> around = this.handlers.stream()
                        .filter(one -> one.first <= place && place < one.end)
                        .toList();
                if (!around.isEmpty()) {
                    guarded.add(new Guarded(row, around));
                }
            }
        }
        boolean isNew = true;
        while (isNew) { // a handler can throw on what it got
            isNew = false;
            for (final Guarded one : guarded) {
                isNew |= this.take(one);
            }
        }
        final List<String> rows = new ArrayList<>();
        for (final Row row : this.body.rows()) {
            final Set<String> found =
                    row.kind() == 'C' ? this.taken.getOrDefault(row.statement(), Set.of()) : Set.<String>of();
            if (!found.isEmpty()) {
                rows.add(row.place() + " value caught-more * " + String.join(",", new TreeSet<>(found)));
            }
        }
        return rows;
    }

    /** Gives what a statement throws to the handlers around it; true if one of them had not got it yet. */
    private boolean take(final Guarded guarded) {
        boolean isNew = false;
        for (final String thrown : this.thrown(guarded.row)) {
            for (final Handler handler : guarded.around) {
                final boolean isWhole = this.takesAll(handler.type, thrown);
                if (isWhole || this.takesSome(handler.type, thrown)) {
                    isNew |= this.taken
                            .computeIfAbsent(handler.start, _ -> new HashSet<>())
                            .add(isWhole ? thrown : handler.type);
                }
                if (isWhole) {
                    break; // nothing of it goes on to the next handler
                }
            }
        }
        return isNew;
    }

    private boolean takesAll(final String handler, final String thrown) {
        final Set<String> above = ABOVE.get(thrown);
        if (above == null) {
            return this.natives.supers(thrown).contains(handler);
        }
        return handler.startsWith(JAVA_LANG)
                && (above.contains(handler.substring(JAVA_LANG.length()))
                        || thrown.equals(handler.substring(JAVA_LANG.length())));
    }

    private boolean takesSome(final String handler, final String thrown) {
        return !ABOVE.containsKey(thrown) && this.natives.supers(handler).contains(thrown);
    }

    private Set<String> thrown(final Row row) {
        return switch (row.kind()) {
            case 'I' -> this.byCall(row);
            case 'L', 'S' -> row.number(4) >= 0 ? this.ifNull(row.cell(4)) : FROM_START;
            case 'A' -> this.byStoreInArray(row);
            case 'B' -> with(this.ifNull(row.cell(3)), "ArrayIndexOutOfBoundsException");
            case 'N' -> this.byNew(row);
            case 'K' -> this.byCast(row);
            case 'O' -> this.byOperation(row);
            case 'E' -> this.byMonitor(row);
            case 'T' -> {
                final Set<String> out = new HashSet<>(this.ifNull(row.cell(3)));
                out.addAll(this.passedOn(row.cell(3), new HashSet<>()));
                yield out;
            }
            default -> Set.of();
        };
    }

    private Set<String> byCall(final Row row) {
        if (!row.isDynamic()) {
            return this.natives.ofCall(this.ofCalls, row);
        }
        return row.cell(7).startsWith("java/lang/invoke/LambdaMetafactory#") ? Set.of() : this.natives.anything();
    }

    private Set<String> byStoreInArray(final Row row) {
        final Set<String> out = with(this.ifNull(row.cell(3)), "ArrayIndexOutOfBoundsException");
        return this.isObject(row.cell(4)) ? with(out, "ArrayStoreException") : out;
    }

    private Set<String> byNew(final Row row) {
        final List<String> sizes = row.size() > 5 ? row.arguments() : List.of();
        final Set<String> out = sizes.isEmpty() ? FROM_START : Set.of("OutOfMemoryError");
        return sizes.stream().allMatch(size -> this.areConstants(size, false))
                ? out
                : with(out, "NegativeArraySizeException");
    }

    private Set<String> byCast(final Row row) {
        final boolean isSafe =
                row.last().equals("added") || row.cell(5).equals("java.lang.Object") || !this.isObject(row.cell(4));
        return isSafe ? Set.of() : Set.of("ClassCastException");
    }

    private Set<String> byOperation(final Row row) {
        if (row.last().equals("length")) {
            return this.ifNull(row.cell(4));
        }
        final boolean isDivision = row.cell(5).equals("/") || row.cell(5).equals("%");
        if (!isDivision) {
            return Set.of();
        }
        final char type = this.numbers.getOrDefault(row.last(), 'I');
        return type == 'D' || type == 'F' || this.areConstants(row.last(), true)
                ? Set.of()
                : Set.of("ArithmeticException");
    }

    private Set<String> byMonitor(final Row row) {
        if (row.cell(4).equals("enter")) {
            return this.ifNull(row.cell(3));
        }
        return this.entered.contains(row.cell(3))
                ? Set.of()
                : with(this.ifNull(row.cell(3)), "IllegalMonitorStateException");
    }

    private static Set<String> with(final Set<String> some, final String more) {
        final Set<String> all = new HashSet<>(some);
        all.add(more);
        return all;
    }

    /** Whether the variable can hold an object: it is of no primitive type, and the solver does not say null. */
    private boolean isObject(final String variable) {
        return !this.numbers.containsKey(variable) && !this.isNull(variable);
    }

    private boolean isNull(final String variable) {
        final int number = Integer.parseInt(variable);
        return number >= 0 && this.nulls.get(number);
    }

    private Set<String> ifNull(final String variable) {
        return this.isNeverNull(variable, Set.of()) ? Set.of() : Set.of(NULL_POINTER);
    }

    private boolean isNeverNull(final String variable, final Set<String> seen) {
        if (seen.contains(variable)) {
            return true;
        }
        final List<Row> rows = this.made.getOrDefault(variable, List.of());
        if (rows.isEmpty()) {
            return variable.equals(this.body.self()) && !variable.equals(Row.NONE);
        }
        final Set<String> now = with(seen, variable);
        return rows.stream()
                .allMatch(row -> row.is("NYC")
                        || row.isText()
                        || row.isDynamic()
                        || (row.is("=K") && this.isNeverNull(row.cell(4), now)));
    }

    /** Whether the variable holds only whole constants that are not negative, or not zero. */
    private boolean areConstants(final String variable, final boolean isForZero) {
        final List<Row> rows = this.made.getOrDefault(variable, List.of());
        for (final Row row : rows) {
            final Matcher whole = WHOLE.matcher(row.kind() == 'V' ? row.cell(4) : "");
            if (!whole.matches()) {
                return false;
            }
            final long value = Long.parseLong(whole.group(1));
            if (isForZero ? value == 0 : value < 0) {
                return false;
            }
        }
        return !rows.isEmpty();
    }

    /** What a statement throws that throws on what a handler got. */
    private Set<String> passedOn(final String variable, final Set<String> seen) {
        if (!seen.add(variable)) {
            return Set.of();
        }
        final List<Row> rows = this.made.getOrDefault(variable, List.of());
        if (rows.isEmpty()) {
            return this.isNull(variable) ? Set.of() : this.natives.anything();
        }
        final Set<String> out = new HashSet<>();
        for (final Row row : rows) {
            if (row.kind() == 'C') {
                out.addAll(this.taken.getOrDefault(row.statement(), Set.of()));
            } else if (row.is("=K")) {
                out.addAll(this.passedOn(row.cell(4), seen));
            } else if (!row.is("NV")) {
                return this.natives.anything();
            }
        }
        return out;
    }
}
