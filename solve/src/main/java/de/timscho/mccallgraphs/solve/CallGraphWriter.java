package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Collects the client call sites of one analysed version and writes them in format T: {@code names.txt} (every method
 * key, sorted by UTF-8 bytes; line n is id n: each reached client method, a leaf without call sites, an abstract or a
 * native one included, and each callee of an edge, so every named method is reached and every reached client method
 * is named; a library method is named only as a callee), the shards {@code 0.txt} to {@code f.txt} (the first hexadecimal digit
 * of the SHA-1 of the caller's class; per caller with sites one line {@code callerId \t bci:id,id;bci~setId;bci:id},
 * callers by id, sites by bytecode index, ids ascending and distinct; {@code bci:} lists the site's direct targets and
 * {@code bci~}, after them when the site has both, the id of its passage set in {@code passages.txt}: the client
 * methods library code reaches from the site's library callees ({@link LibraryPassages})), {@code passages.txt}
 * (line n is passage set n, its nodes ascending and distinct, comma-separated; each distinct set once, numbered in the
 * order the caller rows first name it), {@code unresolved.txt} (the sites and classes the analysis could not resolve
 * and the sites proved dead ({@link Unresolved#DEAD}), {@code caller \t bci \t kind \t detail}, sorted), {@code summary.txt} (the counts of the files), {@code mainreach.txt}
 * when set ({@link #MAIN_REACH}), {@code false-instanceof.txt} when set ({@link #FALSE_INSTANCEOF}) and
 * {@code key.txt}. The text is UTF-8 without a byte order mark, LF only, and holds no time, host or path.
 *
 * <p>While collecting, every method key and context text is numbered once in the order it is first seen, and each
 * node is held as one {@code long} of those numbers. Writing renumbers them in UTF-8 byte order, turns each distinct
 * passage list into its sorted ids once for every site that shares it, writes each distinct passage set of a site once
 * and streams each file row by row.
 */
public final class CallGraphWriter {

    /** The version of format T, written into the summary. */
    static final int FORMAT = 6;

    /** The number of shards: one per hexadecimal digit. */
    static final int SHARDS = 16;

    /** Name of the file of method keys. */
    static final String NAMES = "names.txt";

    /** Name of the file of contexts of a context-sensitive graph: line n is the text of context id n. */
    static final String CONTEXTS = "contexts.txt";

    /** Name of the file of passage sets: line n is the nodes of passage set n. */
    static final String PASSAGES = "passages.txt";

    /** Name of the file of unresolved sites. */
    static final String UNRESOLVED = "unresolved.txt";

    /** Name of the file of counts. */
    static final String SUMMARY = "summary.txt";

    /** Name of the key file. */
    static final String KEY = "key.txt";

    /**
     * Name the key file has while the graph waits for its solved export to be verified ({@link #writePending}): no run
     * takes a graph without {@link #KEY} as current.
     */
    static final String PENDING_KEY = "key.pending";

    /** Name of the file of the allocations dropped under the premise that no integrated server runs. */
    static final String NO_SERVER = "no-server.txt";

    /**
     * Name of the file of the client call sites a false {@code instanceof} test guards ({@link FalseInstanceOf}): one
     * row {@code caller \t bci} per site, sorted by UTF-8 bytes. It is a list for the eye: the test is false for the
     * objects the analysis saw, and it misses objects, so no reader may take these sites as dead. The calls a premise
     * proves dead have their own rows ({@link Unresolved#DEAD}).
     */
    static final String FALSE_INSTANCEOF = "false-instanceof.txt";

    /**
     * Name of the file of a lower bound of the client methods the analysis reached by call edges from the program's own
     * entries on real objects, the fingerprint roots left out and no edge followed that only the roots' mock objects or
     * objects only the roots allocate dispatch, and with the class initializers that methods so reached trigger: one
     * range of method ids {@code first-last} per line, ascending, disjoint and not adjacent. Methods reached only through
     * a class initializer that no listed method triggers, a native callback or a library body the analysis did not
     * process may be missing, so the file is never a complete set: a call site
     * proved dead ({@link Unresolved#DEAD}) counts as dead only when its caller is listed, and the sites of an unlisted caller go to the reader's fallback.
     */
    static final String MAIN_REACH = "mainreach.txt";

    /** The caller and bytecode index columns of a row that belongs to no site (a phantom class). */
    private static final String NO_SITE = "-";

    private static final String WRITING = ".writing";
    private static final String REPLACED = ".replaced";

    /** Kinds of what the analysis could not resolve. */
    public enum Unresolved {
        /**
         * An invokedynamic site the analysis does not model; the detail is the bootstrap method, followed by
         * {@code :} and a reason when there is one ({@code bootstrap:reason}).
         */
        INDY,
        /**
         * A call without targets whose dispatch the analysis reported failed (a receiver object it has no method
         * for); the detail is the method reference. The call is a site of a reached method or one the analysis
         * generated for an invokedynamic site; the row has that site's bytecode index, which may also have edges of
         * the site's other generated calls.
         */
        DISPATCH,
        /**
         * Any other call without targets, of a site of a reached method or generated for one as for
         * {@link #DISPATCH}; the detail is the method reference, and the site's bytecode index may also have edges. The
         * analysis found no receiver object, which is no proof that the client has none: a reader must not take the call
         * as dead.
         */
        EMPTY,
        /**
         * A call without targets that is proved never to run: no object can be its receiver ({@link AbsentReceivers}), or
         * it lies in code a premise makes dead ({@link ClientSideFold}); the detail is the method reference. The only kind
         * that is not unresolved. The summary lists its count only when there is such a row.
         */
        DEAD,
        /**
         * A call of a native method, or of a library method that wraps one ({@link LibraryDowncalls}): the native function
         * may run a callback the client registered; the detail is the callee.
         */
        NATIVE,
        /** A class the analysis could not find; the detail is the class. */
        PHANTOM,
        /**
         * A client site whose passages are incomplete: the library-only closure of a library callee of the site holds
         * a call the analysis left unresolved ({@link LibraryPassages#incomplete}); the detail is that callee. The
         * site keeps its edges and the passages that were resolved.
         */
        PASSAGE,
        /**
         * A {@code VarHandle} access whose handle the analysis did not resolve to one field or array element, or a
         * reference access of {@code Unsafe} ({@link VarHandlePlugin}); the detail is the method reference. Its value
         * was moved coarsely, into every reference field or element of the objects of its first coordinate (every
         * reference static field of the class of a static field base), and the site keeps its edges. The one row
         * that moved nothing is a call of {@code Unsafe#staticFieldBase} inside a field accessor of core reflection
         * whose field the analysis cannot name: the reflection model moves that access at the {@code Field} call.
         */
        VARHANDLE,
        /**
         * A client site that registers an object with code outside the analysed Java code, which calls the object back
         * ({@link UpcallPlugin}); the detail is the registered callback method (abstract or listed), one row each. Every
         * reached registering site has the row, also when its argument gave no edge (no object, a lambda object): the
         * site has an edge only to each implementation the argument's objects dispatch to, whose reference parameters
         * receive no objects, so the callbacks' own sites are incomplete.
         */
        UPCALL,
        /**
         * A reflective call on a class or by a name the analysis does not know ({@code UnresolvedReflection} of the
         * fork); the detail is the method reference. Its result lacks classes or members, so the targets of the calls
         * on what it leads to are incomplete; the site keeps its edges.
         */
        REFLECT;

        /** Returns the kind as the files write it. */
        String text() {
            return this.name().toLowerCase(Locale.ROOT);
        }
    }

    /** The context of every node of a context-insensitive graph; never written. */
    private static final String NO_CONTEXT = "";

    /** A method under a context: a node of the graph. */
    record Node(String method, String context) {}

    /**
     * Returns the node of a method in a context-insensitive graph.
     *
     * @param method the method's key {@code owner#name(desc)}
     * @return the node
     * @throws IllegalArgumentException if the key is malformed
     */
    static Node node(final String method) {
        requireKey(method);
        return new Node(method, NO_CONTEXT);
    }

    /**
     * Returns the node of a method under a context in a context-sensitive graph.
     *
     * @param method the method's key {@code owner#name(desc)}
     * @param context the deterministic text of the context ({@link ContextText})
     * @return the node
     * @throws IllegalArgumentException if the key or the context is malformed
     */
    static Node node(final String method, final String context) {
        requireKey(method);
        requireField(context);
        return new Node(method, context);
    }

    /** Texts numbered in the order they are first seen. */
    private static final class Texts {

        private final Map<String, Integer> ids = new HashMap<>();
        private final List<String> texts = new ArrayList<>();

        /** Returns the number of a text, numbering it if it is new. */
        int intern(final String text) {
            final Integer id = this.ids.get(text);
            if (id != null) {
                return id;
            }
            final int next = this.texts.size();
            this.ids.put(text, next);
            this.texts.add(text);
            return next;
        }

        /** Returns the number of a text already numbered, or null; never numbers it. */
        @Nullable
        Integer find(final String text) {
            return this.ids.get(text);
        }

        String text(final int id) {
            return this.texts.get(id);
        }

        /** Returns the numbers ordered by the UTF-8 bytes of their texts, unsigned: position n holds the id of rank n. */
        int[] byRank() {
            final byte[][] bytes = new byte[this.texts.size()][];
            final Integer[] order = new Integer[bytes.length];
            for (int id = 0; id < bytes.length; id++) {
                bytes[id] = this.texts.get(id).getBytes(StandardCharsets.UTF_8);
                order[id] = id;
            }
            Arrays.sort(order, (left, right) -> Arrays.compareUnsigned(bytes[left], bytes[right]));
            final int[] ranked = new int[order.length];
            for (int rank = 0; rank < order.length; rank++) {
                ranked[rank] = order[rank];
                if (rank > 0 && Arrays.equals(bytes[ranked[rank - 1]], bytes[ranked[rank]])) {
                    throw new IllegalArgumentException("two texts of the call graph have the same UTF-8 bytes (an"
                            + " unpaired surrogate): '" + this.texts.get(ranked[rank]) + "'");
                }
            }
            return ranked;
        }
    }

    /**
     * The sites of one caller method, by caller context number and bytecode index packed into one {@code long}, in an
     * open-addressing table with linear probing.
     */
    private static final class CallerSites {

        private static final int INITIAL = 8;

        /** The 64-bit golden-ratio multiplier of Fibonacci hashing: spreads packed keys over the table. */
        private static final long SPREAD = 0x9E3779B97F4A7C15L;

        private long[] keys = new long[INITIAL];
        private @Nullable Site[] values = new Site[INITIAL];
        private int size;

        /** Returns the site of a caller context number and bytecode index, creating it if it is new. */
        Site site(final int context, final int bci) {
            final long key = pack(context, bci);
            int slot = this.slot(key);
            final Site found = this.values[slot];
            if (found != null) {
                return found;
            }
            if (2 * (this.size + 1) > this.keys.length) {
                this.grow();
                slot = this.slot(key);
            }
            final Site created = new Site();
            this.keys[slot] = key;
            this.values[slot] = created;
            this.size++;
            return created;
        }

        /** Returns the site of a key this table holds. */
        Site get(final long key) {
            return present(this.values[this.slot(key)]);
        }

        /** Returns the held keys, each a caller context number packed with a bytecode index, in table order. */
        long[] keys() {
            final long[] held = new long[this.size];
            int count = 0;
            for (int slot = 0; slot < this.keys.length; slot++) {
                if (this.values[slot] != null) {
                    held[count++] = this.keys[slot];
                }
            }
            return held;
        }

        /** Returns the slot that holds the key, or the empty slot where it goes. */
        private int slot(final long key) {
            final int mask = this.keys.length - 1;
            int slot = (int) ((key * SPREAD) >>> Integer.SIZE) & mask;
            while (this.values[slot] != null && this.keys[slot] != key) {
                slot = (slot + 1) & mask;
            }
            return slot;
        }

        private void grow() {
            final long[] oldKeys = this.keys;
            final @Nullable Site[] oldValues = this.values;
            this.keys = new long[oldKeys.length * 2];
            this.values = new Site[oldKeys.length * 2];
            for (int slot = 0; slot < oldKeys.length; slot++) {
                if (oldValues[slot] != null) {
                    final int moved = this.slot(oldKeys[slot]);
                    this.keys[moved] = oldKeys[slot];
                    this.values[moved] = oldValues[slot];
                }
            }
        }
    }

    /** The callees of one call site: its direct target nodes and the passage lists of its library callees. */
    private static final class Site {

        /** The size up to which a new direct target is checked against every held one. */
        private static final int SCANNED = 16;

        private static final long[] NO_NODES = {};
        private static final int[] NO_LISTS = {};

        private long[] direct = NO_NODES;
        private int directCount;
        private int[] passed = NO_LISTS;
        private int passedCount;

        void addDirect(final long node) {
            if (this.directCount <= SCANNED) {
                for (int index = 0; index < this.directCount; index++) {
                    if (this.direct[index] == node) {
                        return;
                    }
                }
            }
            if (this.directCount == this.direct.length) {
                this.directCount = sortedDistinct(this.direct, this.directCount);
                if (this.directCount == this.direct.length) {
                    this.direct = Arrays.copyOf(this.direct, Math.max(1, this.direct.length * 2));
                }
            }
            this.direct[this.directCount++] = node;
        }

        /** Adds the number of a passage list unless this site holds it already. */
        void addPassed(final int list) {
            for (int index = 0; index < this.passedCount; index++) {
                if (this.passed[index] == list) {
                    return;
                }
            }
            if (this.passedCount == this.passed.length) {
                this.passed = Arrays.copyOf(this.passed, Math.max(1, this.passed.length * 2));
            }
            this.passed[this.passedCount++] = list;
        }
    }

    /**
     * The distinct passage sets of the written sites, numbered in the order the caller rows first name them: the set of
     * a site with one passage list is that list's nodes, of a site with several their sorted union.
     */
    private static final class PassageSets {

        /** Per passage list number, the ranks of its nodes, ascending and distinct. */
        private final List<int[]> lists;

        /** Per passage list number, the id of its set once a site held that list alone; -1 before. */
        private final int[] alone;

        private final Map<NodeSet, Integer> ids = new HashMap<>();
        private final List<int[]> sets = new ArrayList<>();

        PassageSets(final List<int[]> lists) {
            this.lists = lists;
            this.alone = new int[lists.size()];
            Arrays.fill(this.alone, -1);
        }

        /** Returns the id of the passage set of a site that has passages, numbering the set if it is new. */
        int id(final Site site) {
            if (site.passedCount == 1) {
                final int list = site.passed[0];
                if (this.alone[list] < 0) {
                    this.alone[list] = this.intern(this.lists.get(list));
                }
                return this.alone[list];
            }
            return this.intern(merge(site, this.lists));
        }

        /** Returns the ranks of a set's nodes, ascending and distinct. */
        int[] nodes(final int id) {
            return this.sets.get(id);
        }

        /** Returns the number of sets numbered so far. */
        int size() {
            return this.sets.size();
        }

        private int intern(final int[] nodes) {
            final NodeSet key = new NodeSet(nodes);
            final Integer known = this.ids.get(key);
            if (known != null) {
                return known;
            }
            final int next = this.sets.size();
            this.ids.put(key, next);
            this.sets.add(nodes);
            return next;
        }
    }

    /** Node ranks compared by content: the key of a passage set. */
    private static final class NodeSet {

        private final int[] nodes;
        private final int hash;

        NodeSet(final int[] nodes) {
            this.nodes = nodes;
            this.hash = Arrays.hashCode(nodes);
        }

        @Override
        public boolean equals(final @Nullable Object other) {
            return other instanceof NodeSet set && this.hash == set.hash && Arrays.equals(this.nodes, set.nodes);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    private final Texts methods = new Texts();
    private final Texts contexts = new Texts();

    private static final CallerSites[] NO_CALLERS = {};

    /** Per caller method number, its sites; null for a method without any. */
    private @Nullable CallerSites[] callers = NO_CALLERS;

    /** The number of each distinct passage list, by identity: lists are shared between sites and contexts. */
    private final IdentityHashMap<List<Node>, Integer> passageLists = new IdentityHashMap<>();

    /**
     * Per passage list number, the numbers of its nodes in {@link #targets}. The lists hold one entry per passage of
     * every library component, by far the most of all the writer holds, so an entry is one {@code int}.
     */
    private final List<int[]> passageNodes = new ArrayList<>();

    /** The number of each distinct node of the passage lists, by the node packed with collecting numbers. */
    private final Map<Long, Integer> targetNumbers = new HashMap<>();

    /** Per number of a passage node, the node packed with collecting numbers. */
    private long[] targets = new long[16];

    private final boolean contextSensitive;
    private final Set<String> unresolved = new HashSet<>();
    private final Map<Unresolved, Integer> unresolvedCounts = new TreeMap<>();
    private final Map<String, Integer> bootstrapCounts = new HashMap<>();
    private long reachedMethods;
    private @Nullable List<String> droppedAllocations;
    private @Nullable List<String> falseInstanceOfSites;
    private @Nullable Set<String> mainReached;

    /** Creates an empty context-insensitive call graph. */
    public CallGraphWriter() {
        this(false);
    }

    /**
     * Creates an empty call graph.
     *
     * @param contextSensitive whether its edges are context-qualified: then they are added by {@link
     *     #addEdge(String, String, int, String, String)}, the caller rows and callees carry a context id and the
     *     contexts are written to {@code contexts.txt}; else by {@link #addEdge(String, int, String)} without one
     */
    public CallGraphWriter(final boolean contextSensitive) {
        this.contextSensitive = contextSensitive;
    }

    /**
     * Records that the call site at a bytecode index of a client method may call a method, in a context-insensitive
     * graph.
     *
     * @param caller the calling method's key {@code owner#name(desc)}
     * @param bci the bytecode index of the call instruction
     * @param callee the called method's key
     * @throws IllegalArgumentException if a key is malformed or the index is negative
     * @throws IllegalStateException if the graph is context-sensitive
     */
    public void addEdge(final String caller, final int bci, final String callee) {
        if (this.contextSensitive) {
            throw new IllegalStateException("a context-sensitive graph takes context-qualified edges");
        }
        this.put(caller, NO_CONTEXT, bci, callee, NO_CONTEXT);
    }

    /**
     * Records that the call site at a bytecode index of a client method, run under a context, may call a method under
     * a context, in a context-sensitive graph.
     *
     * @param caller the calling method's key {@code owner#name(desc)}
     * @param callerContext the deterministic text of the caller's context ({@link ContextText})
     * @param bci the bytecode index of the call instruction
     * @param callee the called method's key
     * @param calleeContext the deterministic text of the callee's context
     * @throws IllegalArgumentException if a key or context is malformed or the index is negative
     * @throws IllegalStateException if the graph is context-insensitive
     */
    public void addEdge(
            final String caller,
            final String callerContext,
            final int bci,
            final String callee,
            final String calleeContext) {
        if (!this.contextSensitive) {
            throw new IllegalStateException("a context-insensitive graph takes edges without contexts");
        }
        requireField(callerContext);
        requireField(calleeContext);
        this.put(caller, callerContext, bci, callee, calleeContext);
    }

    private void put(
            final String caller,
            final String callerContext,
            final int bci,
            final String callee,
            final String calleeContext) {
        requireKey(caller);
        requireKey(callee);
        if (bci < 0) {
            throw new IllegalArgumentException("negative bytecode index " + bci + " in " + caller);
        }
        final long node = pack(this.methods.intern(callee), this.contexts.intern(calleeContext));
        this.site(caller, callerContext, bci).addDirect(node);
    }

    private Site site(final String caller, final String callerContext, final int bci) {
        final int method = this.methods.intern(caller);
        if (method >= this.callers.length) {
            this.callers = Arrays.copyOf(this.callers, Math.max(method + 1, this.callers.length * 2));
        }
        CallerSites callerSites = this.callers[method];
        if (callerSites == null) {
            callerSites = new CallerSites();
            this.callers[method] = callerSites;
        }
        return callerSites.site(this.contexts.intern(callerContext), bci);
    }

    /**
     * Records passages of the call site at a bytecode index of a client method, in a context-insensitive graph: client
     * methods library code reaches from a library callee of the site.
     *
     * @param caller the calling method's key {@code owner#name(desc)}
     * @param bci the bytecode index of the call instruction
     * @param callees the client methods ({@link #node(String)}); the list is kept, not copied, so it must not change
     * @throws IllegalArgumentException if the caller's key is malformed, the index is negative or a callee has a context
     * @throws IllegalStateException if the graph is context-sensitive
     */
    void addPassages(final String caller, final int bci, final List<Node> callees) {
        if (this.contextSensitive) {
            throw new IllegalStateException("a context-sensitive graph takes context-qualified passages");
        }
        this.putPassages(caller, NO_CONTEXT, bci, callees);
    }

    /**
     * Records passages of the call site at a bytecode index of a client method run under a context, in a
     * context-sensitive graph: client methods under contexts library code reaches from a library callee of the site.
     *
     * @param caller the calling method's key {@code owner#name(desc)}
     * @param callerContext the deterministic text of the caller's context ({@link ContextText})
     * @param bci the bytecode index of the call instruction
     * @param callees the client methods under their contexts ({@link #node(String, String)}); the list is kept, not
     *     copied, so it must not change
     * @throws IllegalArgumentException if the caller's key or context is malformed, the index is negative or a callee
     *     has no context
     * @throws IllegalStateException if the graph is context-insensitive
     */
    void addPassages(final String caller, final String callerContext, final int bci, final List<Node> callees) {
        if (!this.contextSensitive) {
            throw new IllegalStateException("a context-insensitive graph takes passages without contexts");
        }
        requireField(callerContext);
        this.putPassages(caller, callerContext, bci, callees);
    }

    private void putPassages(final String caller, final String callerContext, final int bci, final List<Node> callees) {
        requireKey(caller);
        if (bci < 0) {
            throw new IllegalArgumentException("negative bytecode index " + bci + " in " + caller);
        }
        if (callees.isEmpty()) {
            return;
        }
        // Every list holds nodes of one kind (the factories check their texts), so its first node tells the kind.
        if (callees.getFirst().context().isEmpty() == this.contextSensitive) {
            throw new IllegalArgumentException(
                    (this.contextSensitive ? "a passage without its context" : "a passage with a context") + " in "
                            + caller);
        }
        Integer list = this.passageLists.get(callees);
        if (list == null) {
            list = this.passageNodes.size();
            this.passageNodes.add(this.packList(callees));
            this.passageLists.put(callees, list);
        }
        this.site(caller, callerContext, bci).addPassed(list);
    }

    /**
     * Records a client method the analysis reached, so that it is named even when it has no call site.
     *
     * @param method the method's key {@code owner#name(desc)}
     * @throws IllegalArgumentException if the key is malformed
     */
    public void addReached(final String method) {
        requireKey(method);
        this.methods.intern(method);
    }

    /**
     * Records a call site the analysis could not resolve.
     *
     * @param kind the kind, never {@link Unresolved#PHANTOM}
     * @param caller the calling method's key
     * @param bci the bytecode index of the call instruction
     * @param detail what the kind names: the bootstrap method, method reference or callee
     * @throws IllegalArgumentException if the kind is {@link Unresolved#PHANTOM}, a text is malformed or the index is
     *     negative
     */
    public void addUnresolved(final Unresolved kind, final String caller, final int bci, final String detail) {
        if (kind == Unresolved.PHANTOM) {
            throw new IllegalArgumentException("a phantom class is recorded by addPhantom");
        }
        requireKey(caller);
        if (bci < 0) {
            throw new IllegalArgumentException("negative bytecode index " + bci + " in " + caller);
        }
        if (this.addRow(kind, caller, Integer.toString(bci), detail) && kind == Unresolved.INDY) {
            this.bootstrapCounts.merge(detail, 1, Integer::sum);
        }
    }

    /**
     * Records a class the analysis could not find.
     *
     * @param className the class's internal name
     */
    public void addPhantom(final String className) {
        this.addRow(Unresolved.PHANTOM, NO_SITE, NO_SITE, className);
    }

    /**
     * Sets the number of methods the analysis reached, client and library.
     *
     * @param count the number
     */
    public void setReachedMethods(final long count) {
        this.reachedMethods = count;
    }

    /**
     * Sets the allocations the analysis dropped under the premise that no integrated server runs
     * ({@link NoServerPlugin}): written to {@link #NO_SERVER} with their count in the summary. Without a call (the
     * premise off) neither is written.
     *
     * @param rows one row per dropped site, {@code method \t bci \t allocated class}
     */
    public void setDroppedAllocations(final Collection<String> rows) {
        final List<String> sorted = new ArrayList<>(rows);
        sorted.sort(CallGraphText.BYTE_ORDER);
        this.droppedAllocations = List.copyOf(sorted);
    }

    /**
     * Sets the client call sites a false {@code instanceof} test guards: written to {@link #FALSE_INSTANCEOF} with
     * their count in the summary line {@code false-instanceof}. Without a call neither is written.
     *
     * @param rows one row per site, {@code caller \t bci}; repeats are ignored
     */
    public void setFalseInstanceOfSites(final Collection<String> rows) {
        this.falseInstanceOfSites =
                rows.stream().distinct().sorted(CallGraphText.BYTE_ORDER).toList();
    }

    /**
     * Sets a lower bound of the client methods the analysis reached by call edges from the program's own entries on
     * real objects, the fingerprint roots and the edges only their mock objects or the objects only they allocate
     * dispatch left out, together with the reached class initializers of the classes whose initialization a statement
     * of a method in the set triggers (never a complete set, see {@link #MAIN_REACH}): written to {@link #MAIN_REACH} as
     * ranges of
     * their ids, with their count in the summary line {@code main-reached}. Without a call neither is written. Each
     * method must be named by the time the files are written ({@link #addReached}), or writing fails with an {@link
     * IllegalStateException}; naming is never implied, so the set cannot change the other files.
     *
     * @param reached the methods' keys {@code owner#name(desc)}; repeats are ignored
     * @throws IllegalArgumentException if a key is empty, holds a tab or a line break, or has no {@code #} after a
     *     non-empty owner with a {@code (} after it; nothing else of the key is checked here
     */
    public void setMainReached(final Collection<String> reached) {
        final Set<String> keys = new HashSet<>();
        for (final String method : reached) {
            requireKey(method);
            keys.add(method);
        }
        this.mainReached = Set.copyOf(keys);
    }

    private boolean addRow(final Unresolved kind, final String caller, final String bci, final String detail) {
        requireField(detail);
        final boolean added = this.unresolved.add(caller + '\t' + bci + '\t' + kind.text() + '\t' + detail);
        if (added) {
            this.unresolvedCounts.merge(kind, 1, Integer::sum);
        }
        return added;
    }

    /** Where the files go: opens the writer of a file by name; the caller closes it. */
    @FunctionalInterface
    private interface Target {
        Writer open(String name) throws IOException;
    }

    /**
     * Returns the files of format T, by file name.
     *
     * @param key the lines of the key, sorted by {@link CallGraphKey}
     * @return the text of each file
     * @throws IllegalArgumentException if the key is empty or a line of it holds a line break
     */
    public NavigableMap<String, String> render(final List<String> key) {
        requireKeyLines(key);
        final Map<String, StringWriter> texts = new HashMap<>();
        try {
            this.emit(key, name -> texts.computeIfAbsent(name, file -> new StringWriter()));
        } catch (final IOException e) {
            throw new IllegalStateException("a string writer does not fail", e);
        }
        final NavigableMap<String, String> files = new TreeMap<>();
        texts.forEach((name, text) -> files.put(name, text.toString()));
        return files;
    }

    /**
     * Writes the files of format T into a directory as {@link #write(Path, List)} does, with the key in
     * {@link #PENDING_KEY} in place of {@link #KEY}, so that the graph becomes current only when the key is moved to
     * {@link #KEY} after its solved export was verified ({@link CallGraphRun#verifyExport}).
     *
     * @param directory the directory of the version's call graph
     * @param key the lines of the key
     * @throws IOException if a file cannot be written or moved
     * @throws IllegalArgumentException if the key is empty or a line of it holds a line break
     */
    public void writePending(final Path directory, final List<String> key) throws IOException {
        final WriterStep step = WriterStep.begin("graph: files");
        this.write(directory, key, PENDING_KEY);
        step.end();
    }

    /**
     * Writes the files of format T into a directory, replacing it and everything in it: the files are written into the
     * sibling {@code <name>.writing}, the old directory is moved to {@code <name>.replaced}, the new one moved into
     * place and the old one deleted. On a failure while writing, the staged directory is deleted and the old one is
     * kept.
     *
     * @param directory the directory of the version's call graph
     * @param key the lines of the key
     * @throws IOException if a file cannot be written or moved
     * @throws IllegalArgumentException if the key is empty or a line of it holds a line break
     */
    public void write(final Path directory, final List<String> key) throws IOException {
        this.write(directory, key, KEY);
    }

    /** Writes the files of format T into a directory, the key under the file name {@code keyName}. */
    private void write(final Path directory, final List<String> key, final String keyName) throws IOException {
        requireKeyLines(key);
        final Path staged = sibling(directory, WRITING);
        final Path replaced = sibling(directory, REPLACED);
        deleteFlat(staged);
        deleteFlat(replaced);
        Files.createDirectories(staged);
        try {
            this.emit(
                    key,
                    name -> Files.newBufferedWriter(
                            staged.resolve(KEY.equals(name) ? keyName : name), StandardCharsets.UTF_8));
        } catch (final IOException | RuntimeException e) {
            try {
                deleteFlat(staged);
            } catch (final IOException deleting) {
                e.addSuppressed(deleting);
            }
            throw e;
        }
        if (Files.exists(directory)) {
            Files.move(directory, replaced, StandardCopyOption.ATOMIC_MOVE);
        }
        Files.move(staged, directory, StandardCopyOption.ATOMIC_MOVE);
        deleteFlat(replaced);
    }

    /** Numbers the graph in byte order and streams every file to the target. */
    private void emit(final List<String> key, final Target target) throws IOException {
        final int[] methodsByRank = this.methods.byRank();
        final int[] methodRanks = ranks(methodsByRank);
        final int[] contextsByRank = this.contexts.byRank();
        final int[] contextRanks = ranks(contextsByRank);
        final long[] rankedTargets = this.rankTargets(methodRanks, contextRanks);
        try (Writer names = target.open(NAMES)) {
            for (final int method : methodsByRank) {
                names.write(this.methods.text(method));
                names.write('\n');
            }
        }
        if (this.contextSensitive) {
            try (Writer texts = target.open(CONTEXTS)) {
                for (final int context : contextsByRank) {
                    texts.write(this.contexts.text(context));
                    texts.write('\n');
                }
            }
        }
        final long[] counts = new long[4];
        final PassageSets sets = new PassageSets(this.passageNodes);
        final Writer[] shards = new Writer[SHARDS];
        try {
            for (int shard = 0; shard < SHARDS; shard++) {
                shards[shard] = target.open(Integer.toHexString(shard) + ".txt");
            }
            this.writeRows(shards, methodsByRank, contextsByRank, contextRanks, methodRanks, sets, counts);
        } catch (final IOException | RuntimeException e) {
            try {
                closeAll(shards);
            } catch (final IOException closing) {
                e.addSuppressed(closing);
            }
            throw e;
        }
        closeAll(shards);
        this.writePassageSets(target, sets, rankedTargets);
        writeLines(target, UNRESOLVED, sortedByBytes(this.unresolved));
        writeLines(
                target,
                SUMMARY,
                this.summary(
                        counts[0],
                        counts[1],
                        counts[2],
                        counts[3],
                        sets.size(),
                        this.contextSensitive ? contextsByRank.length : 0));
        this.emitOptional(target, methodRanks);
        writeLines(target, KEY, key);
    }

    /**
     * Streams the files written only when their content was set: {@link #NO_SERVER}, {@link #FALSE_INSTANCEOF} and
     * {@link #MAIN_REACH}.
     */
    private void emitOptional(final Target target, final int[] methodRanks) throws IOException {
        final List<String> dropped = this.droppedAllocations;
        if (dropped != null) {
            writeLines(target, NO_SERVER, dropped);
        }
        final List<String> falseInstanceOf = this.falseInstanceOfSites;
        if (falseInstanceOf != null) {
            writeLines(target, FALSE_INSTANCEOF, falseInstanceOf);
        }
        final Set<String> main = this.mainReached;
        if (main != null) {
            writeLines(target, MAIN_REACH, this.mainReachRanges(main, methodRanks));
        }
    }

    /** The ranges of the ids of the main-reached methods, each a maximal run of consecutive ids. */
    private List<String> mainReachRanges(final Set<String> main, final int[] methodRanks) {
        final int[] ids = new int[main.size()];
        int count = 0;
        for (final String method : main) {
            final Integer number = this.methods.find(method);
            if (number == null) {
                throw new IllegalStateException("a main-reached method is not named: " + method);
            }
            ids[count++] = methodRanks[number];
        }
        Arrays.sort(ids);
        final List<String> ranges = new ArrayList<>();
        int start = 0;
        while (start < ids.length) {
            int end = start;
            while (end + 1 < ids.length && ids[end + 1] == ids[end] + 1) {
                end++;
            }
            ranges.add(ids[start] + "-" + ids[end]);
            start = end + 1;
        }
        return ranges;
    }

    /** Numbers the methods, contexts and nodes of a passage list and returns the numbers of its nodes. */
    private int[] packList(final List<Node> list) {
        final int[] nodes = new int[list.size()];
        for (int index = 0; index < nodes.length; index++) {
            final Node node = list.get(index);
            nodes[index] = this.target(pack(this.methods.intern(node.method()), this.contexts.intern(node.context())));
        }
        return nodes;
    }

    /** Returns the number of a passage node packed with collecting numbers, numbering it if it is new. */
    private int target(final long node) {
        final Integer known = this.targetNumbers.get(node);
        if (known != null) {
            return known;
        }
        final int next = this.targetNumbers.size();
        if (next == this.targets.length) {
            this.targets = Arrays.copyOf(this.targets, next * 2);
        }
        this.targets[next] = node;
        this.targetNumbers.put(node, next);
        return next;
    }

    /**
     * Numbers the passage nodes again so that a node's number is its rank by method id and then context id, and sorts
     * every passage list by it, without the repeated nodes. It changes the lists in place, as a second copy of them
     * would take the most memory of the whole export; the numbers stay valid for passages added later.
     *
     * @return per rank, the node packed with the ids of its method and context
     */
    private long[] rankTargets(final int[] methodRanks, final int[] contextRanks) {
        final long[] ranked = Arrays.copyOf(this.targets, this.targetNumbers.size());
        renumber(ranked, ranked.length, methodRanks, contextRanks);
        final long[] byRank = ranked.clone();
        Arrays.sort(byRank);
        final int[] rankOf = new int[ranked.length];
        final long[] moved = new long[this.targets.length];
        for (int number = 0; number < rankOf.length; number++) {
            rankOf[number] = Arrays.binarySearch(byRank, ranked[number]);
            moved[rankOf[number]] = this.targets[number];
            this.targetNumbers.put(this.targets[number], rankOf[number]);
        }
        this.targets = moved;
        for (int list = 0; list < this.passageNodes.size(); list++) {
            final int[] nodes = this.passageNodes.get(list);
            for (int index = 0; index < nodes.length; index++) {
                nodes[index] = rankOf[nodes[index]];
            }
            final int distinct = sortedDistinct(nodes);
            if (distinct < nodes.length) {
                this.passageNodes.set(list, Arrays.copyOf(nodes, distinct));
            }
        }
        return byRank;
    }

    /** Writes the caller rows, each to its shard, callers by id and contexts by id. */
    private void writeRows(
            final Writer[] shards,
            final int[] methodsByRank,
            final int[] contextsByRank,
            final int[] contextRanks,
            final int[] methodRanks,
            final PassageSets sets,
            final long[] counts)
            throws IOException {
        final StringBuilder row = new StringBuilder();
        for (int rank = 0; rank < methodsByRank.length; rank++) {
            final int method = methodsByRank[rank];
            final CallerSites callerSites = method < this.callers.length ? this.callers[method] : null;
            if (callerSites == null) {
                continue;
            }
            final Writer shard = shards[shard(this.methods.text(method))];
            // Each key becomes the caller context's rank packed with the bytecode index: sorted, the sites come by
            // context id, then by bytecode index, and each context's sites form one run.
            final long[] ordered = callerSites.keys();
            for (int index = 0; index < ordered.length; index++) {
                ordered[index] = pack(contextRanks[(int) (ordered[index] >>> Integer.SIZE)], (int) ordered[index]);
            }
            Arrays.sort(ordered);
            int start = 0;
            while (start < ordered.length) {
                final int contextRank = (int) (ordered[start] >>> Integer.SIZE);
                final int context = contextsByRank[contextRank];
                row.setLength(0);
                this.appendNode(row, rank, contextRank);
                row.append('\t');
                int index = start;
                while (index < ordered.length && (int) (ordered[index] >>> Integer.SIZE) == contextRank) {
                    if (index > start) {
                        row.append(';');
                    }
                    final int bci = (int) ordered[index];
                    this.appendSite(
                            row, bci, callerSites.get(pack(context, bci)), methodRanks, contextRanks, sets, counts);
                    index++;
                }
                row.append('\n');
                shard.append(row);
                counts[0]++;
                start = index;
            }
        }
    }

    /**
     * Appends one site of a caller row's site column, {@code bci:node,node;bci~set} with the direct callee nodes
     * ascending by method id and then context id before the id of the site's passage set, counting the site, its edges
     * and its passage edges into counts.
     */
    private void appendSite(
            final StringBuilder row,
            final int bci,
            final Site site,
            final int[] methodRanks,
            final int[] contextRanks,
            final PassageSets sets,
            final long[] counts) {
        if (site.directCount > 0) {
            final long[] direct = Arrays.copyOf(site.direct, site.directCount);
            renumber(direct, direct.length, methodRanks, contextRanks);
            counts[2] += this.appendList(row, bci, ':', direct, sortedDistinct(direct, direct.length));
            if (site.passedCount > 0) {
                row.append(';');
            }
        }
        if (site.passedCount > 0) {
            final int set = sets.id(site);
            row.append(bci).append('~').append(set);
            counts[3] += sets.nodes(set).length;
        }
        counts[1]++;
    }

    /** Writes {@link #PASSAGES}: line n holds the nodes of passage set n, comma-separated. */
    private void writePassageSets(final Target target, final PassageSets sets, final long[] rankedTargets)
            throws IOException {
        final StringBuilder line = new StringBuilder();
        try (Writer file = target.open(PASSAGES)) {
            for (int set = 0; set < sets.size(); set++) {
                final int[] nodes = sets.nodes(set);
                line.setLength(0);
                for (int index = 0; index < nodes.length; index++) {
                    if (index > 0) {
                        line.append(',');
                    }
                    final long node = rankedTargets[nodes[index]];
                    this.appendNode(line, (int) (node >>> Integer.SIZE), (int) node);
                }
                line.append('\n');
                file.append(line);
            }
        }
    }

    /** The sorted distinct nodes of a site's passage lists; the ranked list itself when the site has one. */
    private static int[] merge(final Site site, final List<int[]> passages) {
        if (site.passedCount == 1) {
            return passages.get(site.passed[0]);
        }
        int total = 0;
        for (int index = 0; index < site.passedCount; index++) {
            total += passages.get(site.passed[index]).length;
        }
        final int[] merged = new int[total];
        int at = 0;
        for (int index = 0; index < site.passedCount; index++) {
            final int[] nodes = passages.get(site.passed[index]);
            System.arraycopy(nodes, 0, merged, at, nodes.length);
            at += nodes.length;
        }
        return Arrays.copyOf(merged, sortedDistinct(merged));
    }

    /** Returns a value read by a key taken from the same map's key set. */
    private static <T> T present(final @Nullable T value) {
        if (value == null) {
            throw new IllegalStateException("a key of the map has no value");
        }
        return value;
    }

    /** Appends {@code bci}, the mark and the first count nodes, comma-separated; returns count. */
    private int appendList(
            final StringBuilder row, final int bci, final char mark, final long[] nodes, final int count) {
        row.append(bci).append(mark);
        for (int index = 0; index < count; index++) {
            if (index > 0) {
                row.append(',');
            }
            this.appendNode(row, (int) (nodes[index] >>> Integer.SIZE), (int) nodes[index]);
        }
        return count;
    }

    /** Appends a node: the method id, followed by {@code @} and the context id in a context-sensitive graph. */
    private void appendNode(final StringBuilder row, final int method, final int context) {
        row.append(method);
        if (this.contextSensitive) {
            row.append('@').append(context);
        }
    }

    /** Packs a method number and a context number into one value that orders by method, then context. */
    private static long pack(final int method, final int context) {
        return ((long) method << Integer.SIZE) | Integer.toUnsignedLong(context);
    }

    /** Replaces the first count nodes, packed with collecting numbers, by the same nodes packed with ranks. */
    private static void renumber(
            final long[] nodes, final int count, final int[] methodRanks, final int[] contextRanks) {
        for (int index = 0; index < count; index++) {
            nodes[index] = pack(methodRanks[(int) (nodes[index] >>> Integer.SIZE)], contextRanks[(int) nodes[index]]);
        }
    }

    /** Sorts the values and moves the distinct ones to the front; returns their number. */
    private static int sortedDistinct(final int[] values) {
        Arrays.sort(values);
        int distinct = 0;
        for (final int value : values) {
            if (distinct == 0 || values[distinct - 1] != value) {
                values[distinct++] = value;
            }
        }
        return distinct;
    }

    /** Sorts the first count values and moves the distinct ones to the front; returns their number. */
    private static int sortedDistinct(final long[] values, final int count) {
        Arrays.sort(values, 0, count);
        int distinct = 0;
        for (int index = 0; index < count; index++) {
            if (distinct == 0 || values[distinct - 1] != values[index]) {
                values[distinct++] = values[index];
            }
        }
        return distinct;
    }

    /** Returns, per number, its rank. */
    private static int[] ranks(final int[] byRank) {
        final int[] ranks = new int[byRank.length];
        for (int rank = 0; rank < byRank.length; rank++) {
            ranks[byRank[rank]] = rank;
        }
        return ranks;
    }

    private static List<String> sortedByBytes(final Collection<String> texts) {
        final List<String> sorted = new ArrayList<>(texts);
        sorted.sort(CallGraphText.BYTE_ORDER);
        return sorted;
    }

    private static void writeLines(final Target target, final String name, final List<String> lines)
            throws IOException {
        try (Writer file = target.open(name)) {
            for (final String line : lines) {
                file.write(line);
                file.write('\n');
            }
        }
    }

    private static void closeAll(final Writer[] writers) throws IOException {
        IOException failure = null;
        for (final Writer writer : writers) {
            if (writer == null) {
                continue;
            }
            try {
                writer.close();
            } catch (final IOException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private List<String> summary(
            final long rowCount,
            final long siteCount,
            final long edgeCount,
            final long passageCount,
            final int passageSetCount,
            final int contextCount) {
        final List<String> summary = new ArrayList<>();
        summary.add("format " + FORMAT);
        summary.add("reached-methods " + this.reachedMethods);
        summary.add("callers " + rowCount);
        if (this.contextSensitive) {
            summary.add("contexts " + contextCount);
        }
        summary.add("sites " + siteCount);
        summary.add("edges " + edgeCount);
        summary.add("passage-edges " + passageCount);
        summary.add("passage-sets " + passageSetCount);
        for (final Unresolved kind : Unresolved.values()) {
            final int count = this.unresolvedCounts.getOrDefault(kind, 0);
            if (kind != Unresolved.DEAD || count > 0) {
                summary.add("unresolved " + kind.text() + " " + count);
            }
        }
        final NavigableMap<String, Integer> bootstraps = new TreeMap<>(CallGraphText.BYTE_ORDER);
        bootstraps.putAll(this.bootstrapCounts);
        bootstraps.forEach((bootstrap, count) -> summary.add("indy-bootstrap " + bootstrap + " " + count));
        final List<String> falseInstanceOf = this.falseInstanceOfSites;
        if (falseInstanceOf != null) {
            summary.add("false-instanceof " + falseInstanceOf.size());
        }
        final Set<String> main = this.mainReached;
        if (main != null) {
            summary.add("main-reached " + main.size());
        }
        final List<String> dropped = this.droppedAllocations;
        if (dropped != null) {
            summary.add("no-server-dropped " + dropped.size());
        }
        return summary;
    }

    /**
     * Returns the shard of a method: the first hexadecimal digit of the SHA-1 of its class's internal name.
     *
     * @param method the method key
     * @return the shard, 0 to 15
     */
    static int shard(final String method) {
        final String owner = method.substring(0, method.indexOf('#'));
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-1").digest(owner.getBytes(StandardCharsets.UTF_8));
            return (digest[0] & 0xf0) >>> 4;
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform provides SHA-1", e);
        }
    }

    private static void requireKeyLines(final List<String> key) {
        if (key.isEmpty()) {
            throw new IllegalArgumentException("the call graph has no key");
        }
        for (final String line : key) {
            if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("a line of the call graph contains a line break: " + line);
            }
        }
    }

    private static void requireKey(final String method) {
        requireField(method);
        final int hash = method.indexOf('#');
        if (hash <= 0 || method.indexOf('(', hash) < 0) {
            throw new IllegalArgumentException("not a method key owner#name(desc): " + method);
        }
    }

    private static void requireField(final String text) {
        if (text.isEmpty() || text.indexOf('\t') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("not a field of the call graph: '" + text + "'");
        }
    }

    private static Path sibling(final Path directory, final String suffix) {
        return directory.resolveSibling(directory.getFileName() + suffix);
    }

    /** Deletes a directory of files (format T holds no subdirectory), if it exists. */
    private static void deleteFlat(final Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (final Path file : files) {
                Files.delete(file);
            }
        }
        Files.delete(directory);
    }
}
