package de.timscho.mccallgraphs.solve;

import java.util.List;

/**
 * The facts a solve computed, as {@link SolvedExport} takes them from the solver and {@link SolvedGraphFile} reads them
 * back: int-indexed arrays, every id dense from 0 and assigned in sorted key order, so equal solves give equal graphs.
 * A method, context, context method (node), object, receiver set and synthetic call or variable is named by its id. A
 * call site is named by its container method and a site reference ({@link #siteRef}): the call's statement index in
 * the container's IR, or the id of a synthetic call (a call in no method's IR). The arrays are shared with the reader:
 * never modify them.
 */
final class SolvedGraph {

    /** Method flag: the method's class is in the client jar. */
    static final int CLIENT = 1;

    /** Method flag: the method is an entry of the analysis. */
    static final int ENTRY = 2;

    /** Method flag: the solve reached the method in some context. */
    static final int REACHED = 4;

    /**
     * Method flag: the analysis processed the method's body (it reported the method as new to its plugins), so the
     * method's statements took part in the solve; a reached method whose body the analysis ignored has no such flag.
     */
    static final int PROCESSED = 8;

    /** The bits of an edge's flags that hold the number of its call kind ({@link CallKinds}). */
    static final int KIND_MASK = 7;

    /** Edge flag: {@link UpcallPlugin} added the edge. */
    static final int UPCALL_EDGE = 8;

    /** Object flag: the object is a shared entry receiver of {@link CallGraphEntries}. */
    static final int RECEIVER = 1;

    /** An absent id or reference. */
    static final int NONE = -1;

    /** The fingerprint ints per method: statement count, invoke count, crc32 of the invokes. */
    static final int FINGERPRINT_WIDTH = 3;

    /** The kind of an object. */
    enum ObjectKind {
        /** An allocation by a {@code New} statement. */
        NEW(0),
        /** A mock object an analysis plugin or model created. */
        MOCK(1),
        /** A merged object that stands for several objects. */
        MERGED(2),
        /** Any other object, such as a constant. */
        OTHER(3);

        private final int number;

        ObjectKind(final int number) {
            this.number = number;
        }

        /** The number a stored result holds for this kind. */
        int number() {
            return this.number;
        }
    }

    private final Header header;
    private final Program program;
    private final Graph graph;
    private final Objects objects;
    private final Sites unresolved;
    private final Synthetic synthetic;
    private final Plugins plugins;

    /**
     * Creates the graph.
     *
     * @param header the export's header facts
     * @param program the methods and the phantom classes
     * @param graph the contexts, the context methods, their edges and the receiver sets
     * @param objects the objects the receiver sets name
     * @param unresolved the calls the analysis reported unresolved in client methods
     * @param synthetic the calls in no method's IR
     * @param plugins the plugins' results
     */
    SolvedGraph(
            final Header header,
            final Program program,
            final Graph graph,
            final Objects objects,
            final Sites unresolved,
            final Synthetic synthetic,
            final Plugins plugins) {
        this.header = header;
        this.program = program;
        this.graph = graph;
        this.objects = objects;
        this.unresolved = unresolved;
        this.synthetic = synthetic;
        this.plugins = plugins;
    }

    /**
     * Encodes a site reference.
     *
     * @param index the statement index in the container's IR, or the synthetic call's id
     * @param syntheticCall whether {@code index} is a synthetic call's id
     * @return the reference
     */
    static int siteRef(final int index, final boolean syntheticCall) {
        return (index << 1) | (syntheticCall ? 1 : 0);
    }

    /** Whether a site reference names a synthetic call. */
    static boolean isSynthetic(final int siteRef) {
        return (siteRef & 1) != 0;
    }

    /** The statement index or the synthetic call id of a site reference. */
    static int siteIndex(final int siteRef) {
        return siteRef >>> 1;
    }

    Header header() {
        return this.header;
    }

    Program program() {
        return this.program;
    }

    Graph graph() {
        return this.graph;
    }

    Objects objects() {
        return this.objects;
    }

    /** The calls the analysis reported unresolved in client methods, context-collapsed. */
    Sites unresolved() {
        return this.unresolved;
    }

    Synthetic synthetic() {
        return this.synthetic;
    }

    Plugins plugins() {
        return this.plugins;
    }

    /** A list of call sites: per entry its container method id (or {@link #NONE}) and site reference. */
    static final class Sites {

        private final int[] pairs;

        /**
         * Creates the list.
         *
         * @param pairs method id and site reference per entry
         */
        Sites(final int[] pairs) {
            if (pairs.length % 2 != 0) {
                throw new IllegalArgumentException("site pairs of odd length " + pairs.length);
            }
            this.pairs = pairs;
        }

        int size() {
            return this.pairs.length / 2;
        }

        int method(final int entry) {
            return this.pairs[2 * entry];
        }

        int ref(final int entry) {
            return this.pairs[2 * entry + 1];
        }
    }

    /** Rows of ints in compressed sparse row form: row {@code r} holds the values from start(r) to end(r). */
    static final class Rows {

        private final int[] starts;
        private final int[] values;

        /**
         * Creates the rows.
         *
         * @param starts one start per row plus the end of the last
         * @param values the values of all rows
         */
        Rows(final int[] starts, final int[] values) {
            if (starts.length == 0 || starts[0] != 0 || starts[starts.length - 1] != values.length) {
                throw new IllegalArgumentException("row starts do not cover the values");
            }
            this.starts = starts;
            this.values = values;
        }

        int size() {
            return this.starts.length - 1;
        }

        int start(final int row) {
            return this.starts[row];
        }

        int end(final int row) {
            return this.starts[row + 1];
        }

        int value(final int index) {
            return this.values[index];
        }

        int[] starts() {
            return this.starts;
        }

        int[] values() {
            return this.values;
        }
    }

    /**
     * The header facts.
     *
     * @param key the solve key lines
     * @param contextSensitive whether the solve gave contexts
     * @param reachedMethods the count of methods the solve reached
     */
    record Header(List<String> key, boolean contextSensitive, int reachedMethods) {

        /** Copies the key. */
        Header {
            key = List.copyOf(key);
        }
    }

    /** The methods by key, their flags and IR fingerprints, and the phantom classes. */
    static final class Program {

        private final String[] methodKeys;
        private final int[] methodFlags;
        private final int[] fingerprints;
        private final String[] phantoms;

        /**
         * Creates the program facts.
         *
         * @param methodKeys the method keys ({@code owner#name(desc)}), sorted
         * @param methodFlags per method its flags ({@link #CLIENT}, {@link #ENTRY}, {@link #REACHED},
         *     {@link #PROCESSED})
         * @param fingerprints per method {@link #FINGERPRINT_WIDTH} ints, zero for a method without IR
         * @param phantoms the phantom classes' names, sorted
         */
        Program(final String[] methodKeys, final int[] methodFlags, final int[] fingerprints, final String[] phantoms) {
            if (methodFlags.length != methodKeys.length
                    || fingerprints.length != methodKeys.length * FINGERPRINT_WIDTH) {
                throw new IllegalArgumentException("method columns of different lengths");
            }
            this.methodKeys = methodKeys;
            this.methodFlags = methodFlags;
            this.fingerprints = fingerprints;
            this.phantoms = phantoms;
        }

        String[] methodKeys() {
            return this.methodKeys;
        }

        int[] methodFlags() {
            return this.methodFlags;
        }

        int[] fingerprints() {
            return this.fingerprints;
        }

        String[] phantoms() {
            return this.phantoms;
        }
    }

    /**
     * The contexts, the context methods (nodes), per node its call sites with an edge (a site without one has no callee
     * in that context), per site its receiver set and callees, and the receiver sets.
     */
    static final class Graph {

        private final String[] contexts;
        private final int[] nodeMethods;
        private final int[] nodeContexts;
        private final Edges edges;
        private final Receivers receivers;

        /**
         * Creates the graph part.
         *
         * @param contexts the contexts' texts, id 0 the empty context
         * @param nodeMethods per node its method id
         * @param nodeContexts per node its context id
         * @param edges the call sites and edges
         * @param receivers the receiver sets
         */
        Graph(
                final String[] contexts,
                final int[] nodeMethods,
                final int[] nodeContexts,
                final Edges edges,
                final Receivers receivers) {
            if (nodeContexts.length != nodeMethods.length || edges.sites().size() != nodeMethods.length) {
                throw new IllegalArgumentException("node columns of different lengths");
            }
            this.contexts = contexts;
            this.nodeMethods = nodeMethods;
            this.nodeContexts = nodeContexts;
            this.edges = edges;
            this.receivers = receivers;
        }

        String[] contexts() {
            return this.contexts;
        }

        int[] nodeMethods() {
            return this.nodeMethods;
        }

        int[] nodeContexts() {
            return this.nodeContexts;
        }

        Edges edges() {
            return this.edges;
        }

        Receivers receivers() {
            return this.receivers;
        }
    }

    /**
     * The call sites with an edge per node, sorted by site reference, and their callees, sorted by node id and flags.
     */
    static final class Edges {

        private final Rows sites;
        private final int[] siteReceivers;
        private final Rows callees;
        private final int[] edgeFlags;

        /**
         * Creates the edges.
         *
         * @param sites per node the site references of its sites with an edge
         * @param siteReceivers per site the receiver set id of its base variable, {@link #NONE} for a call without one
         *     or a base without a points-to set
         * @param callees per site the callee node ids
         * @param edgeFlags per edge the number of its call kind ({@link #KIND_MASK}) and {@link #UPCALL_EDGE}
         */
        Edges(final Rows sites, final int[] siteReceivers, final Rows callees, final int[] edgeFlags) {
            if (siteReceivers.length != sites.values().length
                    || callees.size() != sites.values().length
                    || edgeFlags.length != callees.values().length) {
                throw new IllegalArgumentException("edge columns of different lengths");
            }
            this.sites = sites;
            this.siteReceivers = siteReceivers;
            this.callees = callees;
            this.edgeFlags = edgeFlags;
        }

        Rows sites() {
            return this.sites;
        }

        int[] siteReceivers() {
            return this.siteReceivers;
        }

        Rows callees() {
            return this.callees;
        }

        int[] edgeFlags() {
            return this.edgeFlags;
        }
    }

    /**
     * The distinct receiver object sets (heap contexts dropped), each sorted, and the client invokedynamic sites whose
     * result variable holds an object in some context.
     *
     * @param sets per set its object ids
     * @param heldResults the sites whose result holds an object
     */
    record Receivers(Rows sets, Sites heldResults) {}

    /** The objects the receiver sets name. */
    static final class Objects {

        private final String[] types;
        private final int[] kinds;
        private final String[] descriptors;
        private final int[] containers;
        private final int[] flags;
        private final Rows parts;
        private final Sites allocations;

        /**
         * Creates the objects.
         *
         * @param types per object its type's name
         * @param kinds per object the number of its {@link ObjectKind}
         * @param descriptors per mock object its descriptor, empty for any other
         * @param containers per object its container method id or {@link #NONE}, always that for a merged object
         * @param flags per object its flags ({@link #RECEIVER})
         * @param parts per merged object the container method ids of the objects it stands for, sorted
         * @param allocations per object the statement that allocates it ({@code New} or a mock's invoke), method
         *     {@link #NONE} when it has none
         */
        Objects(
                final String[] types,
                final int[] kinds,
                final String[] descriptors,
                final int[] containers,
                final int[] flags,
                final Rows parts,
                final Sites allocations) {
            final int count = types.length;
            if (kinds.length != count
                    || descriptors.length != count
                    || containers.length != count
                    || flags.length != count
                    || parts.size() != count
                    || allocations.size() != count) {
                throw new IllegalArgumentException("object columns of different lengths");
            }
            this.types = types;
            this.kinds = kinds;
            this.descriptors = descriptors;
            this.containers = containers;
            this.flags = flags;
            this.parts = parts;
            this.allocations = allocations;
        }

        String[] types() {
            return this.types;
        }

        int[] kinds() {
            return this.kinds;
        }

        String[] descriptors() {
            return this.descriptors;
        }

        int[] containers() {
            return this.containers;
        }

        int[] flags() {
            return this.flags;
        }

        Rows parts() {
            return this.parts;
        }

        Sites allocations() {
            return this.allocations;
        }
    }

    /**
     * The calls in no method's IR and the variables of theirs that are in no method's IR. A variable reference
     * ({@link #varRef}) is a variable index of the container's IR or a synthetic variable id, {@link #NONE} for none.
     */
    static final class Synthetic {

        private final String[] varTypes;
        private final int[] containers;
        private final int[] kinds;
        private final String[] methodRefs;
        private final int[] lines;
        private final Rows vars;
        private final Sites origins;

        /**
         * Creates the synthetic calls.
         *
         * @param varTypes per synthetic variable its type's name
         * @param containers per call its container method id
         * @param kinds per call the number of its call kind
         * @param methodRefs per call its method reference ({@code owner#subsignature})
         * @param lines per call its line number, {@link #NONE} when it has none
         * @param vars per call its variable references: result, base, then the arguments
         * @param origins per call the record method site it was generated for, method {@link #NONE} for none
         */
        Synthetic(
                final String[] varTypes,
                final int[] containers,
                final int[] kinds,
                final String[] methodRefs,
                final int[] lines,
                final Rows vars,
                final Sites origins) {
            final int count = containers.length;
            if (kinds.length != count
                    || methodRefs.length != count
                    || lines.length != count
                    || vars.size() != count
                    || origins.size() != count) {
                throw new IllegalArgumentException("synthetic call columns of different lengths");
            }
            this.varTypes = varTypes;
            this.containers = containers;
            this.kinds = kinds;
            this.methodRefs = methodRefs;
            this.lines = lines;
            this.vars = vars;
            this.origins = origins;
        }

        /**
         * Encodes a variable reference.
         *
         * @param index the variable's index in the container's IR, or its synthetic id
         * @param syntheticVar whether {@code index} is a synthetic variable id
         * @return the reference
         */
        static int varRef(final int index, final boolean syntheticVar) {
            return (index << 1) | (syntheticVar ? 1 : 0);
        }

        String[] varTypes() {
            return this.varTypes;
        }

        int[] containers() {
            return this.containers;
        }

        int[] kinds() {
            return this.kinds;
        }

        String[] methodRefs() {
            return this.methodRefs;
        }

        int[] lines() {
            return this.lines;
        }

        Rows vars() {
            return this.vars;
        }

        Sites origins() {
            return this.origins;
        }
    }

    /**
     * The plugins' results.
     *
     * @param modelled the record method sites {@link ObjectMethodsPlugin} modelled
     * @param refused the record method sites it refused
     * @param refusals per refused site the refusal's text
     * @param unresolvedHandles the {@code VarHandle} access sites {@link VarHandlePlugin} did not resolve
     * @param unknownClasses the reflective calls on classes or by names the analysis does not know
     * @param registering the reached calls that register callbacks by {@link UpcallPlugin}
     * @param callbacks per registering call the callback method ids, sorted
     * @param dropped the {@code New} statements {@link NoServerPlugin} dropped: container method id and statement index
     *     (a plain index, no site reference), sorted
     * @param falseInstanceOf the calls of reached client methods that a false {@code instanceof} test guards at the
     *     fixpoint ({@link FalseInstanceOf}): container method id and statement index (a plain index, no site
     *     reference), sorted; not to be trusted under {@code only-app}, where a value from library code the solver
     *     did not process points to no object it can hold
     */
    record Plugins(
            Sites modelled,
            Sites refused,
            List<String> refusals,
            Sites unresolvedHandles,
            Sites unknownClasses,
            Sites registering,
            Rows callbacks,
            Sites dropped,
            Sites falseInstanceOf) {

        /** Copies the refusals. */
        Plugins {
            refusals = List.copyOf(refusals);
        }
    }
}
