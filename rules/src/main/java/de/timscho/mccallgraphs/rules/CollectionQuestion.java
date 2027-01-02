package de.timscho.mccallgraphs.rules;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Every way into the collection of one field. Back: each store of the field is followed to where the collection is made,
 * through copies, casts, results of the program's methods, arguments (at most two callers up), functions, streams,
 * copies of collections and other fields. Forth: from there and from every load, whatever is put into it, in whatever
 * method of the program it is handed to. An element is right if its class is a declared one or below it. What does not
 * fit any of this is a problem; a field without a problem is settled.
 */
final class CollectionQuestion {
    private static final int MOST_PLACES = 5_000;
    private static final int DEEPEST = 8;
    private static final int MOST_CALLERS_UP = 2;
    private static final Pattern CLASS_IN_SIGNATURE = Pattern.compile("L([\\w/$]+)(?=[;<])");
    private static final String NO_METHOD = "-";

    /** Classes that are no collections and whose methods are called on one. */
    private static final Set<String> OF_ANY_COLLECTION = Set.of("java/lang/Object", "java/util/stream/Stream");

    private static final Set<String> ENDS_STREAM =
            Set.of("java/util/stream/Stream#toList", "java/util/stream/Stream#collect");

    /** Rows that do nothing with an object but compare it, ask it or give it back. */
    private static final String HARMLESS = "LSFINVYC=KBQOPGTR";

    private final StoredProgram program;
    private final Set<String> declared;
    private final Set<String> problems = new HashSet<>();
    private final Set<String> facts = new TreeSet<>();
    private final Set<Object> seen = new HashSet<>();

    /**
     * The call through which a body was entered.
     *
     * @param body the body with the call
     * @param call the call
     * @param above how that body was entered
     * @param height how many callers up the way has gone
     */
    private record Frame(Body body, Row call, @Nullable Frame above, int height) {}

    private record Visit(String way, String method, String variable, List<String> chain) {}

    private record Function(String method, Body body, Row row) {}

    private static final class TooWideException extends Exception {
        private static final long serialVersionUID = 1L;
    }

    /** What is done with an argument once the caller that gives it is found. */
    @FunctionalInterface
    private interface Step {
        void take(Body body, String variable, @Nullable Row at, @Nullable Frame frame, int height)
                throws TooWideException;
    }

    CollectionQuestion(final StoredProgram program, final Set<String> declared) {
        this.program = program;
        this.declared = declared;
    }

    /** The problems of this field. */
    Set<String> ask(final String field) {
        try {
            this.seen.add(field);
            this.wholeField(field);
        } catch (TooWideException _) {
            this.problems.add("goes to more than 5,000 places");
        }
        return this.problems;
    }

    /** The places the answer rests on. */
    Set<String> facts() {
        return this.facts;
    }

    private void problem(final Body body, final @Nullable Row row, final String why) {
        this.problems.add(body.name() + "[" + (row == null ? NO_METHOD : row.place()) + "] " + why);
    }

    private void fact(final Body body, final @Nullable Row row, final String what) {
        this.facts.add(body.name() + "[" + (row == null ? NO_METHOD : row.place()) + "] " + what);
    }

    /** False if the way was here already by the same calls, or is too deep. */
    private boolean enter(
            final String way,
            final Body body,
            final String variable,
            final @Nullable Row at,
            final @Nullable Frame frame)
            throws TooWideException {
        final List<String> chain = new ArrayList<>();
        for (Frame one = frame; one != null; one = one.above) {
            chain.add(one.body.key() + " " + one.call.place());
        }
        if (!this.seen.add(new Visit(way, body.key(), variable, chain))) {
            return false;
        }
        if (this.seen.size() > MOST_PLACES) {
            throw new TooWideException();
        }
        if (chain.size() > DEEPEST) {
            this.problem(body, at, "more than eight calls deep");
            return false;
        }
        return true;
    }

    private static boolean isContainer(final String descriptor) {
        return Library.CONTAINER.has(Types.plain(descriptor));
    }

    // ---- one element

    private boolean isRight(final String name) {
        return this.program.classes().isBelow(name, this.declared);
    }

    /** A declared type counts if it is right and no interface: the JVM does not check those. */
    private boolean isTold(final String name) {
        return this.isRight(name) && !this.program.classes().isInterface(name);
    }

    /** Asks whether what stands in this variable is of a declared class. */
    private void element(
            final Body body,
            final String variable,
            final @Nullable Row at,
            final @Nullable Frame frame,
            final int height,
            final Set<Place> before)
            throws TooWideException {
        final Set<Place> now = new HashSet<>(before);
        if (!now.add(Place.of(body.key(), variable))) {
            return;
        }
        final int parameter = body.parameters().indexOf(variable);
        if (parameter >= 0) {
            final String name = Types.plain(Types.parameters(body.key()).get(parameter));
            if (this.isTold(name)) {
                this.fact(body, at, "parameter " + name);
            } else {
                this.up(body, parameter, at, frame, height, (b, v, c, f, h) -> this.element(b, v, c, f, h, now));
            }
            return;
        }
        if (variable.equals(body.self())) {
            if (!this.isRight(body.owner())) {
                this.problem(body, at, "puts itself, of another class");
            }
            return;
        }
        for (final Row row : this.defining(body, variable, at)) {
            if (row.is("=K") && !this.isOfRightClass(row)) {
                this.element(body, row.cell(4), at, frame, height, now);
            } else if (!row.isNull()) {
                this.madeElement(body, row);
            }
        }
    }

    private void madeElement(final Body body, final Row row) {
        final String name = this.elementType(row);
        if (this.isOfRightClass(row)) {
            this.fact(body, row, "gives " + name);
        } else {
            this.problem(body, row, "an element of " + (name.isEmpty() ? "a row " + row.kind() : name));
        }
    }

    private boolean isOfRightClass(final Row row) {
        final String name = this.elementType(row);
        return !name.isEmpty() && (row.is("NVK") ? this.isRight(name) : this.isTold(name));
    }

    /** The statements that give the variable a value; none is a problem. */
    private List<Row> defining(final Body body, final String variable, final @Nullable Row at) {
        final List<Row> made = body.made(variable);
        if (made.isEmpty()) {
            this.problem(body, at, "nothing defines v" + variable);
        }
        return made;
    }

    /** The class a statement gives its result; an empty text if it says nothing of it. */
    private String elementType(final Row row) {
        if (row.isText()) {
            return "java/lang/String";
        }
        return switch (row.kind()) {
            case 'N' -> row.cell(4).replace('.', '/');
            case 'K' -> row.cell(5).replace('.', '/');
            case 'L' -> Types.plain(this.program.fieldType(row));
            case 'I' -> row.isDynamic() ? "" : Types.plainResult(row.cell(7));
            default -> "";
        };
    }

    /** Goes to the argument at the call the way came through, or at every caller. */
    private void up(
            final Body body,
            final int parameter,
            final @Nullable Row at,
            final @Nullable Frame frame,
            final int height,
            final Step then)
            throws TooWideException {
        if (frame != null) {
            then.take(frame.body, frame.call.arguments().get(parameter), frame.call, frame.above, frame.height);
            return;
        }
        if (height == MOST_CALLERS_UP) {
            this.problem(body, at, "argument " + parameter + " needs more than two callers");
            return;
        }
        final List<StoredProgram.Use> callers = this.program.callers(body.key());
        if (callers.isEmpty()) {
            this.problem(body, at, "nobody calls it");
        }
        for (final StoredProgram.Use use : callers) {
            final List<String> given = use.row().arguments();
            // a function holds the first arguments; of a method of an object the first one is the object itself
            final int place = use.row().isDynamic() && !use.row().isOfStatic() ? parameter + 1 : parameter;
            if (!use.row().isDynamic() || place < given.size()) {
                then.take(use.body(), given.get(place), use.row(), null, height + 1);
            } else {
                this.problem(
                        use.body(),
                        use.row(),
                        "a function of " + body.name() + " gets argument " + parameter + " from elsewhere");
            }
        }
    }

    // ---- back: what a variable holds

    /** Finds where the collection in this variable is made. */
    private void value(
            final Body body,
            final String variable,
            final @Nullable Row at,
            final @Nullable Frame frame,
            final int height)
            throws TooWideException {
        if (!this.enter("value", body, variable, at, frame)) {
            return;
        }
        final int parameter = body.parameters().indexOf(variable);
        if (parameter >= 0) {
            this.up(body, parameter, at, frame, height, this::value);
            return;
        }
        for (final Row row : this.defining(body, variable, at)) {
            if (row.is("=K")) {
                this.value(body, row.cell(4), row, frame, height);
            } else if (row.kind() == 'N') {
                this.created(body, variable, row, frame);
                this.copied(body, variable, frame, height);
            } else if (row.kind() == 'L') {
                this.otherField(this.program.field(row), body, row);
            } else if (row.isCall() && !row.isDynamic()) {
                this.result(body, variable, row, frame, height);
            } else if (!row.isNull()) {
                this.problem(body, row, "a collection from a row " + row.kind());
            }
        }
    }

    private void created(final Body body, final String variable, final Row row, final @Nullable Frame frame)
            throws TooWideException {
        final String name = row.cell(4).replace('.', '/');
        if (!Library.CONTAINER.has(name) || name.contains("/concurrent/")) { // as OtherWrites leaves out their arrays
            this.problem(body, row, "a collection of an own class or of java.util.concurrent: " + name);
        }
        this.fact(body, row, "makes " + name);
        this.forth(body, variable, frame);
    }

    /** What the constructor of a new collection is given. */
    private void copied(final Body body, final String variable, final @Nullable Frame frame, final int height)
            throws TooWideException {
        for (final Row call : body.calls()) {
            if (call.cell(4).equals(variable) && call.cell(6).endsWith("#<init>")) {
                final List<String> types = Types.parameters(call.cell(7));
                for (int i = 0; i < types.size(); i++) {
                    if (isContainer(types.get(i)) && !Types.plain(types.get(i)).endsWith("Comparator")) {
                        this.value(body, call.arguments().get(i), call, frame, height);
                    }
                }
            }
        }
    }

    /** The stores and loads of another field count as well. */
    private void otherField(final String field, final Body body, final Row row) throws TooWideException {
        if (this.seen.add(field)) {
            this.fact(body, row, "field " + field.substring(0, field.indexOf(':')));
            this.wholeField(field);
        }
    }

    private void wholeField(final String field) throws TooWideException {
        for (final StoredProgram.Use store : this.program.stores(field)) {
            this.value(store.body(), store.row().cell(5), store.row(), null, 0);
        }
        this.onward(field);
    }

    /** The collection stands in this field: what its readers put into it. What else stands there does not matter. */
    private void onward(final String field) throws TooWideException {
        if (this.seen.add(List.of("loads", field))) {
            for (final StoredProgram.Use load : this.program.loads(field)) {
                this.forth(load.body(), load.row().cell(5), null);
            }
        }
    }

    private void result(
            final Body body, final String variable, final Row call, final @Nullable Frame frame, final int height)
            throws TooWideException {
        final String called = call.called();
        if (isListOrCopy(called)) {
            this.copyOrList(body, call, frame, height);
            this.fact(body, call, "from " + called);
            this.forth(body, variable, frame);
        } else if (ENDS_STREAM.contains(called)) {
            if (!this.isPlainEnd(body, call)) {
                this.problem(body, call, "a collector that is not followed");
            }
            this.stream(body, call.cell(4), frame, height);
            this.forth(body, variable, frame);
        } else if (Library.SUPPLIES.has(called)) {
            this.supplied(body, call, frame, height);
        } else if (isReadByAdapter(body, call)) {
            for (final Row one : body.made(call.cell(4))) {
                this.gson(body, one.arguments().getFirst(), one, frame, height);
            }
            this.forth(body, variable, frame);
        } else if (called.equals("com/google/gson/Gson#fromJson")) {
            this.gson(body, call.arguments().get(1), call, frame, height);
        } else if (Library.isForeign(called)) {
            this.problem(body, call, "a collection given by " + called);
        } else {
            for (final String target : this.program.targets(call)) {
                this.returned(target, body, call, frame, height);
            }
            this.forth(body, variable, frame);
        }
    }

    private static boolean isListOrCopy(final String called) {
        return Library.OF.has(called) || Library.EMPTY.has(called) || Library.SAME.has(called);
    }

    private void supplied(final Body body, final Row call, final @Nullable Frame frame, final int height)
            throws TooWideException {
        for (final Function one : this.functions(body, call.cell(4), call, frame, height, Set.of())) {
            if (one.row.arguments().isEmpty()) {
                this.returned(one.method, body, call, frame, height);
            } else {
                this.returned(one.method, one.body, one.row, null, height);
            }
        }
    }

    /** Whether Gson reads the value with an adapter it was just asked for. */
    private static boolean isReadByAdapter(final Body body, final Row call) {
        return call.called().equals("com/google/gson/TypeAdapter#read")
                && body.made(call.cell(4)).stream()
                        .allMatch(one -> one.isCall() && one.called().equals("com/google/gson/Gson#getAdapter"));
    }

    /** Whether the stream ends in a list or set of just its elements. */
    private boolean isPlainEnd(final Body body, final Row call) {
        return !call.called().endsWith("#collect")
                || body.made(call.arguments().getFirst()).stream()
                        .allMatch(one -> one.isCall() && Library.COLLECTOR.has(one.cell(6)));
    }

    /** What a method of a library is given that makes a collection of it. */
    private void copyOrList(final Body body, final Row call, final @Nullable Frame frame, final int height)
            throws TooWideException {
        final String called = call.called();
        final List<String> types = Types.parameters(call.cell(7));
        for (int i = 0; i < types.size(); i++) {
            final String type = types.get(i);
            final String given = call.arguments().get(i);
            if (type.charAt(0) == '[') {
                this.problem(body, call, "an array handed to " + called);
            } else if (isContainer(type)) {
                this.value(body, given, call, frame, height);
            } else if (type.charAt(0) == 'L' && Library.OF.has(called)) {
                this.element(body, given, call, frame, height, Set.of());
            } else if (Library.SAME.has(called) && type.equals("Ljava/lang/Object;")) {
                this.value(body, given, call, frame, height);
            } else if (type.charAt(0) == 'L') {
                this.problem(body, call, Types.plain(type) + " handed to " + called);
            }
        }
    }

    /** What a method of the program gives back. */
    private void returned(
            final String target, final Body body, final Row call, final @Nullable Frame frame, final int height)
            throws TooWideException {
        final String name = target.split("\\(", 2)[0];
        if (Library.isForeign(target)) {
            this.problem(body, call, "a collection given by a function of " + name);
            return;
        }
        final Body callee = this.program.body(target);
        if (callee == null) {
            if (!this.program.isAbstract(target)) {
                this.problem(body, call, "no code of " + name);
            }
            return;
        }
        // behind a function object the arguments of the call are not those of the method
        final boolean isOther = call.isDynamic()
                || (call.called().startsWith("java/util/function/")
                        && (!callee.self().equals(Row.NONE)
                                || callee.parameters().size()
                                        != call.arguments().size()));
        final Frame inner = isOther ? null : new Frame(body, call, frame, height);
        for (final String one : callee.returns()) {
            this.value(callee, one, null, inner, height);
        }
    }

    /** The methods behind the function object in this variable, each with the place where the object is made. */
    private List<Function> functions(
            final Body body,
            final String variable,
            final @Nullable Row at,
            final @Nullable Frame frame,
            final int height,
            final Set<Place> before)
            throws TooWideException {
        final Set<Place> now = new HashSet<>(before);
        final List<Function> found = new ArrayList<>();
        if (!now.add(Place.of(body.key(), variable))) {
            return found;
        }
        final int parameter = body.parameters().indexOf(variable);
        if (parameter >= 0) {
            this.up(
                    body,
                    parameter,
                    at,
                    frame,
                    height,
                    (b, v, c, f, h) -> found.addAll(this.functions(b, v, c, f, h, now)));
            return found;
        }
        for (final Row row : body.made(variable)) {
            if (row.is("=K")) {
                found.addAll(this.functions(body, row.cell(4), row, frame, height, now));
            } else if (row.isDynamic() && row.cell(7).contains("LambdaMetafactory#")) {
                found.add(new Function(row.target(), body, row));
            } else {
                this.problem(body, row, "a function that is not followed");
            }
        }
        return found;
    }

    private void stream(final Body body, final String variable, final @Nullable Frame frame, final int height)
            throws TooWideException {
        for (final Row row : body.made(variable)) {
            final String called = row.isCall() && !row.isDynamic() ? row.called() : "";
            if (Library.SAME_STREAM.has(called)) {
                this.stream(body, row.cell(4), frame, height);
            } else if (called.equals("java/util/stream/Stream#map")) {
                this.mapped(this.functions(body, row.arguments().getFirst(), row, frame, height, Set.of()));
            } else if (Library.STREAM_OF.has(called)) {
                this.value(body, row.cell(4), row, frame, height);
            } else {
                this.problem(body, row, "a stream from " + (called.isEmpty() ? "a row " + row.kind() : called));
            }
        }
    }

    private void mapped(final List<Function> functions) {
        for (final Function one : functions) {
            final boolean isNew = one.method.contains("#<init>");
            final String name =
                    isNew ? one.method.substring(0, one.method.indexOf('#')) : Types.plainResult(one.method);
            if (this.isTold(name) || (isNew && this.isRight(name))) {
                this.fact(one.body, one.row, "maps to " + name);
            } else {
                this.problem(one.body, one.row, "maps to " + name);
            }
        }
    }

    /** The token or class that Gson is told to read. */
    private void gson(
            final Body body,
            final String variable,
            final @Nullable Row at,
            final @Nullable Frame frame,
            final int height)
            throws TooWideException {
        final int parameter = body.parameters().indexOf(variable);
        if (parameter >= 0) {
            this.up(body, parameter, at, frame, height, this::gson);
            return;
        }
        for (final Row row : body.made(variable)) {
            if (row.is("=K") || isTypeOfToken(row)) {
                this.gson(body, row.cell(4), row, frame, height);
            } else if (row.kind() == 'L') {
                for (final StoredProgram.Use store : this.program.stores(this.program.field(row))) {
                    this.gson(store.body(), store.row().cell(5), store.row(), null, height);
                }
            } else if (row.kind() == 'N' && this.program.isToken(row.cell(4).replace('.', '/'))) {
                this.token(body, row);
            } else {
                this.problem(body, row, "Gson reads a type that is not followed");
            }
        }
    }

    private static boolean isTypeOfToken(final Row row) {
        return row.isCall() && !row.isDynamic() && row.called().equals("com/google/gson/reflect/TypeToken#getType");
    }

    /** The classes in the angle brackets of a signature. */
    private static Set<String> classesInside(final String signature) {
        final Set<String> inside = new HashSet<>();
        if (signature.contains("<")) {
            final Matcher one = CLASS_IN_SIGNATURE.matcher(signature.substring(signature.indexOf('<') + 1));
            while (one.find()) {
                inside.add(one.group(1));
            }
        }
        return inside;
    }

    private void token(final Body body, final Row row) {
        final String told = this.program.token(row.cell(4).replace('.', '/'));
        final Set<String> inside = told == null ? Set.of() : classesInside(told);
        final boolean isRight = told != null
                && !inside.isEmpty()
                && told.chars().noneMatch(sign -> sign == '*' || sign == '+' || sign == '-')
                && inside.stream().allMatch(this::isRight);
        if (isRight) {
            this.fact(body, row, "Gson reads " + told);
        } else {
            this.problem(body, row, "Gson reads " + (told == null ? "a type it does not name" : told));
        }
    }

    // ---- forth: what is done with the collection

    private void forth(final Body body, final String variable, final @Nullable Frame frame) throws TooWideException {
        if (!this.enter("forth", body, variable, null, frame)) {
            return;
        }
        if (body.returns().contains(variable)) {
            this.givenBack(body, frame);
        }
        for (final Row row : body.rows()) {
            if (row.isCall()) {
                this.forthInCall(body, variable, row, frame);
            } else {
                this.forthIn(body, variable, row, frame);
            }
        }
    }

    private void forthIn(final Body body, final String variable, final Row row, final @Nullable Frame frame)
            throws TooWideException {
        if (row.is("=K")) {
            if (row.cell(4).equals(variable)) {
                this.forth(body, row.cell(3), frame);
            }
        } else if (row.kind() == 'S') {
            if (row.cell(5).equals(variable)) {
                this.stored(body, row, frame);
            }
        } else if (!row.is(HARMLESS) && names(row, 4, variable)) {
            this.problem(body, row, "goes into a row " + row.kind());
        }
    }

    private void forthInCall(final Body body, final String variable, final Row call, final @Nullable Frame frame)
            throws TooWideException {
        final boolean isGiven = call.arguments().contains(variable);
        if (call.isDynamic()) {
            if (isGiven) {
                this.captured(body, variable, call);
            }
            return;
        }
        if (call.cell(4).equals(variable)) {
            this.calledOn(body, call, frame);
        }
        if (isGiven) {
            this.handed(body, variable, call, frame);
        }
    }

    private void givenBack(final Body body, final @Nullable Frame frame) throws TooWideException {
        if (frame != null) {
            if (!frame.call.cell(3).equals(Row.NONE)) {
                this.forth(frame.body, frame.call.cell(3), frame.above);
            }
            return;
        }
        for (final StoredProgram.Use use : this.program.callers(body.key())) {
            if (use.row().isDynamic()) {
                this.problem(use.body(), use.row(), "the result of " + body.name() + " goes to who calls the function");
            } else if (!use.row().cell(3).equals(Row.NONE)) {
                this.forth(use.body(), use.row().cell(3), null);
            }
        }
    }

    private void stored(final Body body, final Row row, final @Nullable Frame frame) throws TooWideException {
        if (isContainer(this.program.fieldType(row))) {
            this.onward(this.program.field(row));
        } else if (isOfSelf(body, row)) {
            this.held(body, body.self(), frame);
        } else {
            this.problem(body, row, "stands in " + this.program.field(row));
        }
    }

    /** Whether the statement stores into a field of the method's own object. */
    private static boolean isOfSelf(final Body body, final Row store) {
        return store.cell(4).equals(body.self()) && !body.self().equals(Row.NONE);
    }

    private static boolean names(final Row row, final int from, final String variable) {
        return row.size() > from
                && List.of(String.join(" ", row.from(from)).split("[ ,\\[\\]]+", -1))
                        .contains(variable);
    }

    /**
     * What is in this variable may hold the collection somewhere, or be it: it is followed until it is a text or a
     * number. A collection taken out of it, by a cast or by a field, may be ours and is a problem. Into itself anybody
     * may put: it was made by somebody else.
     */
    private void held(final Body body, final String variable, final @Nullable Frame frame) throws TooWideException {
        if (variable.equals(Row.NONE) || !this.enter("held", body, variable, null, frame)) {
            return;
        }
        if (variable.equals(body.self()) && body.key().contains("#<init>(")) {
            if (frame != null) {
                this.held(frame.body, frame.call.cell(4), frame.above);
            } else {
                this.problem(body, null, "made at a place that is not known");
            }
        }
        if (body.returns().contains(variable)) {
            if (frame != null) {
                this.held(frame.body, frame.call.cell(3), frame.above);
            } else {
                this.problem(body, null, "hands on a thing that holds it");
            }
        }
        for (final Row row : body.rows()) {
            this.heldIn(body, variable, row, frame);
        }
    }

    private void heldIn(final Body body, final String variable, final Row row, final @Nullable Frame frame)
            throws TooWideException {
        if (row.kind() == '=' && row.cell(4).equals(variable)) {
            this.held(body, row.cell(3), frame);
        } else if (row.kind() == 'K' && row.cell(4).equals(variable)) {
            this.takenOut(body, row, "L" + row.cell(5).replace('.', '/') + ";", row.cell(3), frame);
        } else if (row.kind() == 'L' && row.cell(4).equals(variable)) {
            this.takenOut(body, row, this.program.fieldType(row), row.cell(5), frame);
        } else if (row.kind() == 'S' && row.cell(5).equals(variable)) {
            this.holderStored(body, row, frame);
        } else {
            this.heldElsewhere(body, variable, row, frame);
        }
    }

    private void heldElsewhere(final Body body, final String variable, final Row row, final @Nullable Frame frame)
            throws TooWideException {
        if (row.isDynamic()) {
            if (row.arguments().contains(variable) && !row.cell(7).contains("StringConcatFactory#")) {
                this.problem(body, row, "a function keeps a thing that holds it");
            }
        } else if (row.isCall()) {
            if (row.cell(4).equals(variable) || row.arguments().contains(variable)) {
                this.holderCall(body, variable, row, frame);
            }
        } else if (!row.is(HARMLESS) && names(row, 2, variable)) {
            this.problem(body, row, "a thing that holds it goes into a row " + row.kind());
        }
    }

    private void holderStored(final Body body, final Row row, final @Nullable Frame frame) throws TooWideException {
        final String field = this.program.field(row);
        if (!this.program.fieldType(row).equals("Ljava/lang/Object;")) { // few read it: all of them are asked
            for (final StoredProgram.Use load : this.program.loads(field)) {
                this.held(load.body(), load.row().cell(5), null);
            }
        } else if (isOfSelf(body, row)) {
            this.held(body, body.self(), frame);
        } else {
            this.problem(body, row, "a thing that holds it stands in " + field);
        }
    }

    /** Something of this declared type comes out of a thing that holds the collection. */
    private void takenOut(
            final Body body, final Row row, final String type, final String result, final @Nullable Frame frame)
            throws TooWideException {
        if (isContainer(type)) {
            this.problem(body, row, "a " + Types.plain(type) + " out of a thing that holds it");
        } else if (Types.isObject(type) && !type.equals("Ljava/lang/String;")) {
            this.held(body, result, frame);
        }
    }

    private void holderCall(final Body body, final String variable, final Row call, final @Nullable Frame frame)
            throws TooWideException {
        final String called = call.called();
        final List<String> given = call.arguments();
        if (!Library.isForeign(called)) {
            final Frame inner = new Frame(body, call, frame, 0);
            for (final String target : this.program.targets(call)) {
                final Body callee = this.program.body(target);
                if (callee != null) {
                    this.holderPassed(callee, variable, call, inner);
                }
            }
            return;
        }
        if (given.contains(variable) && !Library.READS.has(called)) {
            if (!Library.CONTAINER.has(called) || !Library.PUTS.has(called)) {
                this.problem(body, call, "a thing that holds it is handed to " + called);
                return;
            }
            this.held(body, call.cell(4), frame);
        }
        if (call.cell(4).equals(variable)) {
            this.holderAsked(body, call, frame);
        }
    }

    private void holderPassed(final Body callee, final String variable, final Row call, final Frame inner)
            throws TooWideException {
        if (call.cell(4).equals(variable)) {
            this.held(callee, callee.self(), inner);
        }
        final List<String> given = call.arguments();
        for (int i = 0; i < given.size(); i++) {
            if (given.get(i).equals(variable)) {
                this.held(callee, callee.parameters().get(i), inner);
            }
        }
    }

    private void holderAsked(final Body body, final Row call, final @Nullable Frame frame) throws TooWideException {
        if (!Library.ASKS_HOLDER.has(call.called())) {
            this.problem(body, call, "a thing that holds it is asked for " + call.called());
            return;
        }
        final List<String> types = Types.parameters(call.cell(7));
        for (int i = 0; i < types.size(); i++) {
            if (types.get(i).startsWith("Ljava/util/function/") || types.get(i).startsWith("Ljava/util/Comparator;")) {
                this.holderToFunction(body, call.arguments().get(i), call, frame);
            }
        }
        // what a stream or a list gives back holds it too; a list made by a view or by toList is a holder, not ours
        final String result = Types.result(call.cell(7));
        if (Types.isObject(result) && !result.equals("Ljava/lang/String;")) {
            this.held(body, call.cell(3), frame);
        }
    }

    /** A function that gets the thing: its first argument holds the collection. */
    private void holderToFunction(final Body body, final String function, final Row at, final @Nullable Frame frame)
            throws TooWideException {
        String variable = function;
        for (final Row row : body.made(function)) {
            if (row.isCall() && !row.isDynamic() && row.called().equals("java/util/Comparator#comparing")) {
                variable = row.arguments().getFirst();
            }
        }
        for (final Function one : this.functions(body, variable, at, frame, 0, Set.of())) {
            final Body callee = this.program.body(one.method);
            if (!one.row.arguments().isEmpty() || Library.OTHER.has(one.method) || callee == null) {
                this.problem(
                        one.body,
                        one.row,
                        "a function of " + one.method.split("\\(", 2)[0] + " gets a thing that holds it");
                continue;
            }
            // what it gives back is in the result of the call, which is followed anyway
            final Frame inner = new Frame(body, at.withoutResult(), frame, 0);
            this.held(callee, callee.self(), inner);
            for (final String parameter : callee.parameters()) {
                this.held(callee, parameter, inner);
            }
        }
    }

    /** A call on the collection itself. */
    private void calledOn(final Body body, final Row call, final @Nullable Frame frame) throws TooWideException {
        final String called = call.called();
        final String owner = called.substring(0, called.indexOf('#'));
        if (!Library.CONTAINER.has(owner) && !OF_ANY_COLLECTION.contains(owner)) {
            this.handed(body, call.cell(4), call, frame);
        } else if (Library.PUTS.has(called)) {
            this.puts(body, call, frame);
        } else if (Library.PUTS_ALL.has(called)) {
            this.putsAll(body, call, frame);
        } else if (Library.PUTS_BY_FUNCTION.has(called)) {
            this.problem(body, call, "puts by a function: " + called);
        } else if (Library.VIEW.has(called) && !call.cell(3).equals(Row.NONE)) {
            this.viewed(body, call, frame);
        }
    }

    private void puts(final Body body, final Row call, final @Nullable Frame frame) throws TooWideException {
        final List<String> types = Types.parameters(call.cell(7));
        for (int i = 0; i < types.size(); i++) {
            if (Types.isObject(types.get(i))) {
                this.element(body, call.arguments().get(i), call, frame, 0, Set.of());
            }
        }
    }

    private void putsAll(final Body body, final Row call, final @Nullable Frame frame) throws TooWideException {
        final List<String> types = Types.parameters(call.cell(7));
        for (int i = 0; i < types.size(); i++) {
            if (types.get(i).charAt(0) == 'L') {
                this.value(body, call.arguments().get(i), call, frame, 0);
            }
        }
    }

    private void viewed(final Body body, final Row call, final @Nullable Frame frame) throws TooWideException {
        final String called = call.called();
        if (body.calls().stream().anyMatch(one -> Library.WRITES_ENTRY.has(one.cell(6)))) {
            this.problem(body, call, "a view of it, and an entry or iterator is written in the same method");
        }
        if (!called.endsWith("entrySet") && !called.endsWith("EntrySet") && !called.endsWith("listIterator")) {
            this.forth(body, call.cell(3), frame);
        }
    }

    /** The collection is an argument, or the receiver of a call that is none of a collection. */
    private void handed(final Body body, final String variable, final Row call, final @Nullable Frame frame)
            throws TooWideException {
        final String called = call.called();
        if (Library.CALLS_FUNCTION.has(called)) {
            final int height = frame == null ? 0 : frame.height;
            for (final Function one : this.functions(body, call.cell(4), call, frame, height, Set.of())) {
                this.handedToFunction(body, variable, call, one, frame);
            }
        } else if (Library.SAME.has(called)) {
            if (!call.cell(3).equals(Row.NONE)) {
                this.forth(body, call.cell(3), frame);
            }
        } else if (Library.isForeign(called)) {
            if (!Library.READS.has(called)) {
                this.problem(body, call, "handed to " + called);
            }
        } else {
            for (final String target : this.program.targets(call)) {
                this.into(body, call, target, call.arguments(), variable, new Frame(body, call, frame, 0));
            }
        }
    }

    private void handedToFunction(
            final Body body,
            final String variable,
            final Row call,
            final Function function,
            final @Nullable Frame frame)
            throws TooWideException {
        final List<String> given = new ArrayList<>(
                function.row.arguments().stream().map(_ -> "held").toList());
        Frame inner = given.isEmpty() ? new Frame(body, call, frame, 0) : null;
        given.addAll(call.arguments());
        final Body callee = this.program.body(function.method);
        if (!Library.isForeign(function.method)
                && callee != null
                && !callee.self().equals(Row.NONE)) {
            if (given.getFirst().equals(variable)) { // behind a function object the receiver is the first argument
                this.problem(
                        body,
                        call,
                        "the receiver of a function " + function.method.split("\\(", 2)[0]);
            }
            given.removeFirst();
            inner = null;
        }
        this.into(body, call, function.method, given, variable, inner);
    }

    private void into(
            final Body body,
            final Row call,
            final String target,
            final List<String> given,
            final String variable,
            final @Nullable Frame inner)
            throws TooWideException {
        if (Library.isForeign(target)) {
            final String name = target.split("\\(", 2)[0];
            if (!Library.READS.has(name)) {
                this.problem(body, call, "handed to " + name + " by a function");
            }
            return;
        }
        final Body callee = this.program.body(target);
        if (callee == null) {
            return;
        }
        final List<String> types = Types.parameters(target);
        for (int i = 0; i < Math.min(given.size(), callee.parameters().size()); i++) {
            if (given.get(i).equals(variable)
                    && (types.get(i).equals("Ljava/lang/Object;") || isContainer(types.get(i)))) {
                this.forth(callee, callee.parameters().get(i), inner);
            }
        }
    }

    /** A function keeps the collection. */
    private void captured(final Body body, final String variable, final Row call) throws TooWideException {
        if (!call.cell(7).contains("LambdaMetafactory#")) {
            if (!call.cell(7).contains("StringConcatFactory#")) {
                this.problem(body, call, "goes into a call made at run time");
            }
            return;
        }
        final String target = call.target();
        final Body callee = Library.OTHER.has(target) ? null : this.program.body(target);
        final String name = target.split("\\(", 2)[0];
        if (callee == null) {
            if (!Library.READS.has(name) && !Library.CONTAINER.has(target)) {
                this.problem(body, call, "held by a function of " + name);
            }
            return;
        }
        List<String> given = call.arguments();
        if (!callee.self().equals(Row.NONE)) {
            if (given.getFirst().equals(variable)) {
                this.problem(body, call, "the receiver of a function");
            }
            given = given.subList(1, given.size());
        }
        this.forthAsArgument(callee, given, variable);
    }

    private void forthAsArgument(final Body callee, final List<String> given, final String variable)
            throws TooWideException {
        for (int i = 0; i < given.size(); i++) {
            if (given.get(i).equals(variable)) {
                this.forth(callee, callee.parameters().get(i), null);
            }
        }
    }
}
