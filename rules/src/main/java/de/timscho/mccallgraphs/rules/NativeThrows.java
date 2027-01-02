package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * What comes out of native bodies, by the calls of the graph. A call that can reach one can throw any unchecked
 * exception. It can also throw a checked one that a native method it can reach declares, or a class below it, if the
 * called method declares that class, one above it or one below it. A call with a mark can reach every native method; but
 * not one with the mark of an edge into a native method, as that edge is known.
 */
final class NativeThrows {
    /** Every exception the JVM throws itself, without its package. */
    static final Set<String> BY_JVM = Set.of(
            "NullPointerException",
            "ClassCastException",
            "ArithmeticException",
            "ArrayStoreException",
            "NegativeArraySizeException",
            "ArrayIndexOutOfBoundsException",
            "IllegalMonitorStateException",
            "StackOverflowError",
            "OutOfMemoryError",
            "UnsatisfiedLinkError");

    private static final List<String> UNCHECKED = List.of("java.lang.RuntimeException", "java.lang.Error");

    private final ClassTable classes;
    private final Graph graph;
    private final Marks marks;

    /** The exceptions each method declares, by the method with a dotted class. */
    private final Map<String, List<String>> declared = new HashMap<>();

    /** The checked exceptions of reached native methods. The bit behind the place of a name stands for it. */
    private final List<String> checked;

    /** All names, and the first bit, which stands for a native body alone. */
    private final BitSet all = new BitSet();

    private final BitSet[] reached;
    private final Set<String> anything = new HashSet<>(BY_JVM);
    private final Map<String, List<Thrown>> ofMethods = new HashMap<>();
    private final Map<Question, Set<String>> answers = new HashMap<>();

    /** An exception a call can throw if it reaches the native methods that declare the name with this number. */
    private record Thrown(int checked, String exception) {}

    private record Question(String method, BitSet reached) {}

    NativeThrows(final RawResult raw, final List<String> declaredRows) throws IOException {
        this.classes = raw.classes().dotted();
        this.graph = raw.graph();
        this.marks = raw.marks();
        final Map<String, List<String>> ofNatives = new HashMap<>();
        for (final String row : declaredRows) {
            final String[] cells = row.split("\t", -1);
            final List<String> names = List.of(cells[2].split(",", -1));
            final int end = cells[0].indexOf('#');
            this.declared.put(cells[0].substring(0, end).replace('/', '.') + cells[0].substring(end), names);
            if (cells[1].equals("native")) {
                ofNatives.put(cells[0], names);
            }
        }
        final Set<String> names = new TreeSet<>();
        final Set<String> natives = new HashSet<>();
        raw.methods().forEach((method, state) -> {
            if (state.equals("reached-native")) {
                natives.add(method);
                names.addAll(ofNatives.getOrDefault(method, List.of()));
            }
        });
        // MethodHandle declares Throwable: that is what its target throws, no exception of native code
        names.removeIf(name -> name.equals("java.lang.Throwable") || this.classes.isBelow(name, UNCHECKED));
        this.checked = new ArrayList<>(names);
        this.all.set(0, this.checked.size() + 1);
        this.anything.addAll(UNCHECKED);
        this.anything.addAll(names);
        this.reached = this.walk(natives, ofNatives);
    }

    /** All that can come out of code nobody knows. */
    Set<String> anything() {
        return Collections.unmodifiableSet(this.anything);
    }

    /** For each method what it can reach. */
    private BitSet[] walk(final Set<String> natives, final Map<String, List<String>> ofNatives) {
        final BitSet[] bits = new BitSet[this.graph.size()];
        for (int i = 0; i < bits.length; i++) {
            bits[i] = this.ofBody(this.graph.key(i), natives, ofNatives);
        }
        for (final int caller : this.graph.callers()) {
            if (!this.openCalls(this.graph.key(caller)).isEmpty()) {
                bits[caller] = this.all;
            }
        }
        this.spread(bits);
        return bits;
    }

    /** The callers of each method, by its number. */
    private @Nullable IntList[] callers() {
        final @Nullable IntList[] callers = new IntList[this.graph.size()];
        for (final int caller : this.graph.callers()) {
            for (final long call : this.graph.calls(caller)) {
                this.graph.targets(Graph.setOf(call), target -> {
                    IntList ofTarget = callers[target];
                    if (ofTarget == null) {
                        ofTarget = new IntList();
                        callers[target] = ofTarget;
                    }
                    ofTarget.addNew(caller);
                });
            }
        }
        return callers;
    }

    /** Gives each caller what its targets have, until nothing changes. */
    private void spread(final BitSet[] bits) {
        final @Nullable IntList[] callers = this.callers();
        final Deque<Integer> todo = new ArrayDeque<>();
        for (int i = 0; i < bits.length; i++) {
            if (!bits[i].isEmpty()) {
                todo.push(i);
            }
        }
        while (!todo.isEmpty()) {
            final int one = todo.pop();
            final IntList ofOne = callers[one];
            for (int i = 0; ofOne != null && i < ofOne.size(); i++) {
                final int caller = ofOne.get(i);
                final BitSet more = (BitSet) bits[one].clone();
                more.or(bits[caller]);
                if (!more.equals(bits[caller])) {
                    bits[caller] = more;
                    todo.push(caller);
                }
            }
        }
    }

    private BitSet ofBody(final String method, final Set<String> natives, final Map<String, List<String>> ofNatives) {
        final String state = this.marks.of(method).state();
        if (state.equals("model") || state.equals("phantom") || state.equals("abstract")) {
            return this.all;
        }
        final BitSet bits = new BitSet();
        if (natives.contains(method)) {
            bits.set(0);
            for (final String name : ofNatives.getOrDefault(method, List.of())) {
                final int place = this.checked.indexOf(name);
                if (place >= 0) {
                    bits.set(place + 1);
                }
            }
        } else if (state.startsWith("native")) {
            bits.set(0);
        }
        return bits;
    }

    /** The statements of a method's calls whose targets are not all known. */
    private Set<Integer> openCalls(final String method) {
        final Set<Integer> open = new HashSet<>();
        for (final List<String> mark : this.marks.of(method).calls()) {
            if (!mark.get(2).equals("into-native")) {
                open.add(Marks.statement(mark));
            }
        }
        return open;
    }

    /** For each call of a method what it can reach. A call that is missing here is in code no solved call enters. */
    Map<Integer, BitSet> ofCalls(final String method) {
        final Map<Integer, BitSet> found = new HashMap<>();
        final int number = this.graph.find(method);
        if (number >= 0) {
            for (final long call : this.graph.calls(number)) {
                final BitSet bits = found.computeIfAbsent(Graph.statement(call), _ -> new BitSet());
                this.graph.targets(Graph.setOf(call), target -> bits.or(this.reached[target]));
            }
        }
        for (final int statement : this.openCalls(method)) {
            found.put(statement, this.all);
        }
        return found;
    }

    /** What a call can throw: the exceptions of the JVM as their short names, the others with their package. */
    Set<String> ofCall(final Map<Integer, BitSet> ofCalls, final Row call) {
        final BitSet bits = ofCalls.getOrDefault(call.statement(), this.all);
        if (bits.isEmpty()) {
            return BY_JVM;
        }
        return this.answers.computeIfAbsent(new Question(call.cell(6) + " " + call.cell(7), bits), _ -> {
            final Set<String> thrown = new HashSet<>(BY_JVM);
            thrown.addAll(UNCHECKED);
            for (final Thrown one : this.ofMethod(call.cell(6), call.cell(7))) {
                if (bits.get(one.checked + 1)) {
                    thrown.add(one.exception);
                }
            }
            return thrown;
        });
    }

    private List<Thrown> ofMethod(final String method, final String descriptor) {
        return this.ofMethods.computeIfAbsent(method + " " + descriptor, _ -> {
            final int end = method.indexOf('#');
            final List<Thrown> found = new ArrayList<>();
            for (final String owner : this.classes.supers(method.substring(0, end))) {
                for (final String name :
                        this.declared.getOrDefault(owner + method.substring(end) + descriptor, List.of())) {
                    for (int i = 0; i < this.checked.size(); i++) {
                        final String one = this.checked.get(i);
                        if (this.classes.supers(one).contains(name)) {
                            found.add(new Thrown(i, one));
                        } else if (this.classes.supers(name).contains(one)) {
                            found.add(new Thrown(i, name));
                        }
                    }
                }
            }
            return found;
        });
    }

    Collection<String> supers(final String name) {
        return this.classes.supers(name);
    }
}
