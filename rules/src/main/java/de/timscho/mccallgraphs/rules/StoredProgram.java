package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The stored code with the questions a person asks an IDE: who calls a method, who uses a field, which body runs. */
final class StoredProgram {
    private static final String TOKEN = "com/google/gson/reflect/TypeToken";
    private static final Pattern TOKEN_SIGNATURE = Pattern.compile("L[\\w/$]+<(.*)>;");

    private final Code code;
    private final ClassTable classes;
    private final Map<String, String> methods;
    private final List<String> fields;
    private final Map<String, Integer> fieldNumbers = new HashMap<>();

    /** The bodies that call a method with this name and descriptor, {@code #m(I)V}, of whatever class. */
    private final Map<String, IntList> byCalled = new HashMap<>();

    /** The bodies that load or store a field. */
    private final Map<Integer, IntList> byField = new HashMap<>();

    /** The type each class below Gson's TypeToken stands for. */
    private final Map<String, String> tokens = new HashMap<>();

    private final Map<String, Body> bodies = new HashMap<>();

    /** A statement and the body it stands in. */
    record Use(Body body, Row row) {}

    private StoredProgram(final RawResult raw) throws IOException {
        this.code = raw.code();
        this.classes = raw.classes();
        this.methods = raw.methods();
        this.fields = raw.fields();
        for (int i = 0; i < this.fields.size(); i++) {
            this.fieldNumbers.put(this.fields.get(i), i);
        }
    }

    static StoredProgram read(final RawResult raw, final ClassFiles files) throws IOException {
        final StoredProgram program = new StoredProgram(raw);
        for (int i = 0; i < program.code.size(); i++) {
            for (final Row row : program.code.body(i).rows()) {
                if (row.isCall()) {
                    final String called = row.target();
                    final String tail = called.substring(Math.max(0, called.indexOf('#')));
                    program.byCalled.computeIfAbsent(tail, _ -> new IntList()).addNew(i);
                } else if (row.is("LS")) {
                    program.byField
                            .computeIfAbsent(row.number(3), _ -> new IntList())
                            .addNew(i);
                }
            }
        }
        for (final String type : program.classes.subs(TOKEN)) {
            final Matcher signature = TOKEN_SIGNATURE.matcher(files.signature(type));
            if (signature.matches()) {
                program.tokens.put(type, signature.group(1));
            }
        }
        return program;
    }

    ClassTable classes() {
        return this.classes;
    }

    List<String> fields() {
        return this.fields;
    }

    /** The field a statement loads or stores. */
    String field(final Row row) {
        return this.fields.get(row.number(3));
    }

    /** The class of the field a statement loads or stores. */
    String fieldType(final Row row) {
        final String field = this.field(row);
        return field.substring(field.indexOf(':') + 1);
    }

    /** The type a class below TypeToken stands for, from its class file; null if it is not one type. */
    @Nullable
    String token(final String type) {
        return this.tokens.get(type);
    }

    boolean isToken(final String type) {
        return this.classes.supers(type).contains(TOKEN);
    }

    @Nullable
    Body body(final String method) {
        final Body known = this.bodies.get(method);
        if (known != null) {
            return known;
        }
        final Body read = this.code.find(method);
        if (read != null) {
            this.bodies.put(method, read);
        }
        return read;
    }

    private List<Body> bodies(final @Nullable IntList numbers) {
        final List<Body> found = new ArrayList<>();
        for (int i = 0; numbers != null && i < numbers.size(); i++) {
            final Body body = this.body(this.code.key(numbers.get(i)));
            if (body != null) {
                found.add(body);
            }
        }
        return found;
    }

    /** The calls of methods whose name and descriptor has the wanted text, each with its body. */
    List<Use> callsOf(final Predicate<String> isWanted) {
        final List<Use> found = new ArrayList<>();
        this.byCalled.forEach((tail, numbers) -> {
            if (isWanted.test(tail)) {
                for (final Body body : this.bodies(numbers)) {
                    body.calls().stream()
                            .filter(row -> row.target().endsWith(tail))
                            .forEach(row -> found.add(new Use(body, row)));
                }
            }
        });
        return found;
    }

    /** The calls that can run a method by its name and the classes above and below its own, and functions made of it. */
    List<Use> callers(final String method) {
        final String owner = method.substring(0, method.indexOf('#'));
        final String tail = method.substring(method.indexOf('#'));
        final Set<String> related = new HashSet<>(this.classes.supers(owner));
        related.addAll(this.classes.subs(owner));
        final List<Use> found = new ArrayList<>();
        for (final Body body : this.bodies(this.byCalled.get(tail))) {
            for (final Row call : body.calls()) {
                final String called = call.target();
                final int end = called.indexOf('#');
                if (end >= 0 && called.substring(end).equals(tail) && related.contains(called.substring(0, end))) {
                    found.add(new Use(body, call));
                }
            }
        }
        return found;
    }

    List<Use> loads(final String field) {
        return this.uses(field, 'L');
    }

    List<Use> stores(final String field) {
        return this.uses(field, 'S');
    }

    private List<Use> uses(final String field, final char kind) {
        final int number = this.fieldNumbers.getOrDefault(field, -1);
        final List<Use> found = new ArrayList<>();
        for (final Body body : this.bodies(this.byField.get(number))) {
            for (final Row row : body.rows()) {
                if (row.kind() == kind && row.number(3) == number) {
                    found.add(new Use(body, row));
                }
            }
        }
        return found;
    }

    /** The methods a call can run, by the class files: of the class itself or the nearest above, and of those below. */
    Set<String> targets(final Row call) {
        final String called = call.called();
        final String owner = called.substring(0, called.indexOf('#'));
        final String tail = called.substring(called.indexOf('#')) + call.cell(7);
        final boolean isFixed =
                call.dispatch().equals("static") || call.dispatch().equals("special");
        final Set<String> found = new TreeSet<>();
        for (final String one : isFixed ? Set.of(owner) : this.classes.subs(owner)) {
            if (this.methods.containsKey(one + tail)) {
                found.add(one + tail);
            }
        }
        final Deque<String> todo =
                new ArrayDeque<>(this.methods.containsKey(owner + tail) ? List.of() : this.classes.above(owner));
        while (!todo.isEmpty()) {
            final String one = todo.remove();
            if (this.methods.containsKey(one + tail)) {
                found.add(one + tail);
                break;
            }
            todo.addAll(this.classes.above(one));
        }
        return found;
    }

    /** Whether the class file has the method without a body. */
    boolean isAbstract(final String method) {
        return "abstract".equals(this.methods.get(method));
    }
}
