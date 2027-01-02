package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Signatures;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;

/**
 * Places the calls the analysis adds to a client method beside the method's own code at the instruction they stand
 * for, since such a call has no invoke instruction of its own:
 *
 * <ul>
 *   <li>the solver's call of {@code Finalizer#register} for an allocation of a class that overrides {@code finalize}
 *       goes to that allocation's {@code new} instruction: the allocation whose result is the call's argument, on the
 *       call's line;
 *   <li>the calls on a string builder by which the analysis models a string concatenation invokedynamic site go to
 *       that site: the site whose result the builder's {@code toString} call assigns, from the arguments the builder
 *       appends.
 * </ul>
 *
 * <p>The added calls are read from the export's synthetic call rows ({@link SolvedGraph.Synthetic}): their kind, method
 * reference, line and variable references, a variable of the container's IR resolved through the IR the replay checked
 * against the solve's. A call that fits neither, or whose instruction is not unique, fails the run. Several candidates
 * are accepted only where they are interchangeable, so that each receives the same edges: allocations of one class, or
 * concatenation sites with the same arguments.
 */
final class SyntheticSites {

    /** The position of a synthetic call's result among its variable references. */
    private static final int RESULT = 0;

    /** The position of a synthetic call's base among its variable references. */
    private static final int BASE = 1;

    /** The position of a synthetic call's first argument among its variable references. */
    private static final int ARGUMENTS = 2;

    private final BciIndex index;
    private final Map<Invoke, Integer> bcis;
    private final CallGraphReplay replay;
    private final SolvedGraph.Synthetic rows;

    /** The method reference text of {@code Finalizer#register}, or null when the world has no such method. */
    private final @Nullable String finalizerRegister;

    /** Per builder ({@link #builder}) of a concatenation model, its {@code toString} call, which assigns the result. */
    private final Map<Long, Integer> builderResults = new HashMap<>();

    /** Per builder ({@link #builder}) of a concatenation model, how often its other calls pass each variable. */
    private final Map<Long, Map<Integer, Integer>> builderArguments = new HashMap<>();

    /** The concatenation sites that received a model's calls. */
    private final Set<Invoke> modelledSites = new HashSet<>();

    /**
     * Prepares the placement.
     *
     * @param index the client jar's instructions
     * @param bcis the bytecode index of each call site of the reached client methods
     * @param replay the export's ids resolved against the solve's world
     * @param hierarchy the class hierarchy of that world
     * @param added the synthetic call ids of the calls added to client methods that have edges
     * @throws IllegalStateException if two calls on one builder assign a result
     */
    SyntheticSites(
            final BciIndex index,
            final Map<Invoke, Integer> bcis,
            final CallGraphReplay replay,
            final ClassHierarchy hierarchy,
            final int[] added) {
        this.index = index;
        this.bcis = bcis;
        this.replay = replay;
        this.rows = replay.graph().synthetic();
        final JMethod register = hierarchy.getJREMethod(Signatures.FINALIZER_REGISTER);
        this.finalizerRegister =
                register == null ? null : register.getDeclaringClass().getName() + "#" + register.getSubsignature();
        for (final int call : added) {
            final int base = this.var(call, BASE);
            if (base == SolvedGraph.NONE) {
                continue;
            }
            final long builder = this.builder(call, base);
            final int result = this.var(call, RESULT);
            if (result == SolvedGraph.NONE) {
                final Map<Integer, Integer> arguments =
                        this.builderArguments.computeIfAbsent(builder, key -> new HashMap<>());
                for (final int argument : this.arguments(call)) {
                    arguments.merge(argument, 1, Integer::sum);
                }
            } else {
                final Integer previous = this.builderResults.put(builder, call);
                if (previous != null) {
                    throw new IllegalStateException("two calls on " + this.describeVar(call, base) + " in "
                            + this.containerKey(call) + " assign a result");
                }
            }
        }
    }

    /**
     * Returns the bytecode indexes of the instructions an added call stands for.
     *
     * @param call the synthetic call id of a call the analysis added to a reached client method
     * @return the bytecode indexes, at least one
     * @throws IllegalStateException if the call stands for no instruction this placement knows, or not for a unique
     *     one
     */
    int[] place(final int call) {
        if (this.rows.kinds()[call] == CallKinds.number(CallKind.STATIC)
                && this.rows.methodRefs()[call].equals(this.finalizerRegister)) {
            return this.allocation(call, this.argument(call, 0));
        }
        final int base = this.var(call, BASE);
        if (base != SolvedGraph.NONE && isSyntheticVar(base)) {
            return this.concatenation(call, base);
        }
        throw new IllegalStateException(this.describe(call) + " stands for no instruction of the class file");
    }

    /** The allocations of class instances in a method's code, in code order. */
    static List<New> allocations(final JMethod container) {
        final List<New> allocations = new ArrayList<>();
        for (final Stmt stmt : container.getIR()) {
            if (stmt instanceof New allocation && allocation.getRValue() instanceof NewInstance) {
                allocations.add(allocation);
            }
        }
        return allocations;
    }

    /**
     * The {@code new} instructions of the allocations whose result is the variable {@code object} refers to, on the
     * call's line. A synthetic variable is the result of no allocation of the container's code.
     */
    private int[] allocation(final int call, final int object) {
        final JMethod container = this.container(call);
        final List<New> allocations = allocations(container);
        final int line = this.rows.lines()[call];
        final List<Integer> candidates = new ArrayList<>();
        for (int position = 0; position < allocations.size(); position++) {
            final New allocation = allocations.get(position);
            if (object == irRef(allocation.getLValue()) && allocation.getLineNumber() == line) {
                candidates.add(position);
            }
        }
        if (candidates.isEmpty()
                || candidates.stream()
                                .map(position ->
                                        allocations.get(position).getRValue().getType())
                                .distinct()
                                .count()
                        != 1) {
            throw new IllegalStateException(this.describe(call) + " has " + candidates.size()
                    + " allocations of its argument on its line, not of one class");
        }
        final String methodKey = CallGraphDump.key(container);
        final List<BciIndex.Site> instructions = this.index.allocations(
                container.getDeclaringClass().getName().replace('.', '/'),
                methodKey.substring(methodKey.indexOf('#') + 1));
        if (instructions == null) {
            throw new IllegalStateException("the client jar has no code of " + methodKey);
        }
        final int[] result = new int[candidates.size()];
        for (int candidate = 0; candidate < result.length; candidate++) {
            result[candidate] = allocationBci(methodKey, allocations, candidates.get(candidate), instructions);
        }
        return result;
    }

    /**
     * The bytecode index of an allocation: the n-th allocation of a class is the n-th {@code new} instruction of that
     * class, their counts agree, and so do their lines where both have one.
     */
    static int allocationBci(
            final String methodKey,
            final List<New> allocations,
            final int position,
            final List<BciIndex.Site> instructions) {
        final New allocation = allocations.get(position);
        final String type = internalName(allocation.getRValue().getType());
        final int bci = allocation.getBytecodeIndex();
        if (instructions.stream()
                .noneMatch(site -> site.bci() == bci && site.key().equals(type))) {
            throw new IllegalStateException("no new of " + type + " at " + bci + " of " + methodKey);
        }
        return bci;
    }

    /**
     * The concatenation sites whose result the builder's {@code toString} call assigns and whose appended arguments
     * are those the builder's other calls pass. Sites with the same result and the same arguments receive the same
     * calls, so the builder's calls go to each of them. A synthetic result or argument is no variable of a site.
     */
    private int[] concatenation(final int call, final int base) {
        final long builder = this.builder(call, base);
        final Integer toString = this.builderResults.get(builder);
        if (toString == null) {
            throw new IllegalStateException(this.describe(call) + " is on a variable outside the method's code that "
                    + "no call assigns a result from");
        }
        final int result = this.var(toString, RESULT);
        final Map<Integer, Integer> arguments = this.builderArguments.getOrDefault(builder, Map.of());
        final List<Invoke> sites = new ArrayList<>();
        for (final Invoke site : this.container(call).getIR().invokes(true).toList()) {
            if (site.getInvokeExp() instanceof InvokeDynamic dynamic
                    && irRef(site.getLValue()) == result
                    && isConcatenation(dynamic)
                    && counts(appended(site)).equals(arguments)) {
                sites.add(site);
            }
        }
        if (sites.isEmpty()) {
            throw new IllegalStateException(this.describe(call) + " models no concatenation site that assigns its "
                    + "result from the arguments its builder appends");
        }
        final int[] placed = new int[sites.size()];
        for (int site = 0; site < placed.length; site++) {
            final Integer bci = this.bcis.get(sites.get(site));
            if (bci == null) {
                throw new IllegalStateException(this.describe(call) + " models a site without a bytecode index");
            }
            placed[site] = bci;
        }
        this.modelledSites.addAll(sites);
        return placed;
    }

    /**
     * Returns whether {@link #place} put a model's calls at a call site, so that the analysis modelled it.
     *
     * @param site a call site of a reached client method
     * @return whether a placed call stands for the site
     */
    boolean isModelled(final Invoke site) {
        return this.modelledSites.contains(site);
    }

    private static boolean isConcatenation(final InvokeDynamic dynamic) {
        final JMethod bootstrap = dynamic.getBootstrapMethodRef().resolveNullable();
        return bootstrap != null && bootstrap.getSignature().equals(Signatures.STRING_CONCAT_FACTORY_MAKE);
    }

    /** The references of the arguments of a concatenation site that the model appends: those of a class type. */
    private static List<Integer> appended(final Invoke site) {
        return site.getInvokeExp().getArgs().stream()
                .filter(argument -> argument.getType() instanceof ClassType)
                .map(SyntheticSites::irRef)
                .toList();
    }

    private static Map<Integer, Integer> counts(final List<Integer> variables) {
        final Map<Integer, Integer> counts = new HashMap<>();
        variables.forEach(variable -> counts.merge(variable, 1, Integer::sum));
        return counts;
    }

    /** The reference of a variable of a container's IR ({@link SolvedGraph.Synthetic#varRef}), NONE for none. */
    private static int irRef(final @Nullable Var var) {
        return var == null ? SolvedGraph.NONE : SolvedGraph.Synthetic.varRef(var.getIndex(), false);
    }

    private static boolean isSyntheticVar(final int varRef) {
        return (varRef & 1) != 0;
    }

    /** A builder's key: its call's container and its variable reference. */
    private long builder(final int call, final int base) {
        return ((long) this.rows.containers()[call] << Integer.SIZE) | (base & 0xFFFF_FFFFL);
    }

    /** A variable reference of a synthetic call: its result, its base or an argument by position. */
    private int var(final int call, final int position) {
        return this.rows.vars().values()[this.rows.vars().starts()[call] + position];
    }

    private int argument(final int call, final int argument) {
        final int at = ARGUMENTS + argument;
        if (this.rows.vars().starts()[call] + at >= this.rows.vars().starts()[call + 1]) {
            throw new IllegalStateException(this.describe(call) + " has no argument " + argument);
        }
        return this.var(call, at);
    }

    private int[] arguments(final int call) {
        final int start = this.rows.vars().starts()[call] + ARGUMENTS;
        final int end = this.rows.vars().starts()[call + 1];
        final int[] arguments = new int[end - start];
        System.arraycopy(this.rows.vars().values(), start, arguments, 0, arguments.length);
        return arguments;
    }

    private JMethod container(final int call) {
        return this.replay.method(this.rows.containers()[call]);
    }

    private String containerKey(final int call) {
        return this.replay.graph().program().methodKeys()[this.rows.containers()[call]];
    }

    /** A variable reference as text: the IR variable's name, or the synthetic variable's id and type. */
    private String describeVar(final int call, final int varRef) {
        final int id = varRef >>> 1;
        if (isSyntheticVar(varRef)) {
            return "the synthetic variable " + id + " of type " + this.rows.varTypes()[id];
        }
        final IR ir = this.container(call).getIR();
        return ir.getVar(id).getName();
    }

    private static String internalName(final Type type) {
        return type.getName().replace('.', '/');
    }

    /** The call as text: its method reference's owner and name, its container and its line. */
    private String describe(final int call) {
        final String methodRef = this.rows.methodRefs()[call];
        final int hash = methodRef.indexOf('#');
        final int space = methodRef.indexOf(' ', hash);
        final int open = methodRef.indexOf('(', space);
        final String name =
                space < 0 || open < 0 ? methodRef.substring(hash + 1) : methodRef.substring(space + 1, open);
        return "the call " + methodRef.substring(0, hash).replace('.', '/') + "#" + name
                + " that the analysis added to " + this.containerKey(call) + " (line "
                + this.rows.lines()[call] + ")";
    }

    /**
     * Returns whether a synthetic call was added to a client method: its container is a client method and it was
     * generated for no record method site.
     *
     * @param call the synthetic call id
     * @param replay the export's ids resolved against the solve's world
     * @param client the client's classes
     * @return whether the call was added to a client method
     */
    static boolean isAdded(final int call, final CallGraphReplay replay, final ClientClasses client) {
        final SolvedGraph.Synthetic rows = replay.graph().synthetic();
        return rows.origins().method(call) == SolvedGraph.NONE
                && client.contains(replay.method(rows.containers()[call]).getDeclaringClass());
    }
}
