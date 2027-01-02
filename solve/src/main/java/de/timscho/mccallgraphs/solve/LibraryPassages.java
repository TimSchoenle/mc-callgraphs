package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The client methods library code runs: for a library method, every client method that a path of calls through
 * library methods only reaches from it, each path stopping at its first client method (a client method's own calls are
 * its own call sites' edges). These are the passages of a client call site whose callee is that library method: a
 * lambda body {@code HashMap#computeIfAbsent} runs, a client override a library {@code forEach} calls.
 *
 * <p>The passages are computed over the analysis's nodes, methods under contexts, so a passage names the client method
 * under the context the library code calls it in. Under the profiles' context selectors every library method has the
 * empty context only, so its passages are the union over all of its callers: context-insensitive passages, through
 * which a hub such as {@code ImmutableList#forEach} merges every caller's lambdas.
 *
 * <p>Each library node is visited once, on demand, by an iterative Tarjan walk over the library nodes only, and the
 * passages are memoised per strongly connected component, which a component computes from its members' client callees
 * and its successor components' passages once it is complete. Time is O(V + E) for the walk over the library nodes and
 * edges reached, plus the merges, O(sum over components of the passages of their successor components), each merge
 * deduplicated through a stamp array over the client ids and sorted once. A component without client callees of its own
 * whose successors have one non-empty set shares that set, and a computed set equal to an earlier one is dropped for
 * it, so equal sets are one array. Memory: the distinct sets kept, plus per library node an id map entry, three ints of
 * walk state and a bit, per client node an id map entry, per distinct set a map entry, and per component a list slot, an
 * owner int and an incompleteness bit, all held until the instance is dropped.
 *
 * <p>The passages are those of the edges the analysis resolved: a library call the analysis leaves unresolved (a
 * failed dispatch, a phantom class, an unmodelled bootstrap method, a native method) contributes no passage. Instead such a call makes
 * the passages of every library node whose library-only paths reach the node holding it incomplete ({@link
 * #incomplete}), so that the client site calling such a node can be marked. Whether a node holds an unresolved call is
 * asked at most once per library node, when its component completes, and not at all once the component is known to be
 * incomplete (a successor component is, or a member asked before holds one): the question may be costly (the call
 * graph's predicate builds the method's IR). A component is incomplete when a member holds one or a successor component
 * is incomplete, kept as one bit per component. Not seen: a library class initializer the analysis runs as an implicit
 * entry is no callee of the node that triggers it, so the client methods it reaches are no passages of that node.
 *
 * <p>Not thread-safe, and unusable after the callee function or the unresolved-call predicate throws (the call graph's
 * predicate, {@code SolvedGraphDump#holdsUnresolved}, throws what building a method's IR, {@code JMethod#getIR}, throws).
 *
 * @param <N> the node type: a method under a context
 */
final class LibraryPassages<N> {

    private static final int[] NONE = {};
    private static final int UNSEEN = -1;
    /** The owners of the passage sets a component merges: more than one. */
    private static final int MANY = -2;

    private final Function<N, ? extends Collection<N>> callees;
    private final Predicate<N> client;
    private final Predicate<N> holdsUnresolved;

    /** The ids of the library nodes met, as roots or callees; dense, in meeting order. */
    private final Map<N, Integer> libraryIds = new HashMap<>();

    private final List<N> libraryNodes = new ArrayList<>();

    /** The ids of the client nodes met as callees of library nodes; dense, in meeting order. */
    private final Map<N, Integer> clientIds = new HashMap<>();

    private final List<N> clients = new ArrayList<>();

    /** Per library node: its library callees (ids) and its client callees (client ids), until its component is done. */
    private final List<int[]> librarySuccessors = new ArrayList<>();

    private final List<int[]> clientSuccessors = new ArrayList<>();

    /** Per library node: Tarjan's visiting index and low link, and its component once complete ({@link #UNSEEN} before). */
    private int[] index = new int[16];

    private int[] low = new int[16];
    private int[] component = new int[16];
    private final BitSet onStack = new BitSet();

    /** Per component: the passages, client ids ascending and distinct. */
    private final List<int[]> passages = new ArrayList<>();

    /** Per distinct set computed: the component that computed it first. */
    private final Map<Passed, Integer> computed = new HashMap<>();

    /** Per component: the component that computed its passages first, itself or the one whose set it shares. */
    private final IntStack owners = new IntStack();

    /** Per component: whether its library-only paths reach a node holding an unresolved call. */
    private final BitSet incompleteComponents = new BitSet();

    /** Per client id, the last component that merged it: deduplicates one merge without clearing. */
    private int[] stamp = new int[16];

    private int visited;

    /**
     * Creates the computation.
     *
     * @param callees the callee nodes of a node: every method a call site of it may call
     * @param client whether a node is client code; every other node is library code
     * @param holdsUnresolved whether a library node holds a call the analysis left unresolved; never asked of a client
     *     node, at most once of a library node, and not of one whose component is already known to be incomplete
     */
    LibraryPassages(
            final Function<N, ? extends Collection<N>> callees,
            final Predicate<N> client,
            final Predicate<N> holdsUnresolved) {
        this.callees = callees;
        this.client = client;
        this.holdsUnresolved = holdsUnresolved;
    }

    /**
     * Returns the passages of a library node: the client nodes library-only paths reach from it.
     *
     * @param library a library node
     * @return the client ids ({@link #client(int)}), ascending and distinct; the same array for every node of one
     *     component and shared with a successor whose set it equals by construction, never to be modified
     * @throws IllegalArgumentException if the node is client code
     */
    int[] of(final N library) {
        return this.passages.get(this.componentOf(library));
    }

    /**
     * Returns whether the passages of a library node are incomplete: whether a library-only path from it (the node
     * itself included) reaches a library node that holds a call the analysis left unresolved.
     *
     * @param library a library node
     * @return true if its passages may lack client nodes the unresolved call would have reached
     * @throws IllegalArgumentException if the node is client code
     */
    boolean incomplete(final N library) {
        return this.incompleteComponents.get(this.componentOf(library));
    }

    /** The component of a library node, walking it first if it is new. */
    private int componentOf(final N library) {
        if (this.client.test(library)) {
            throw new IllegalArgumentException("a client method has no passages: " + library);
        }
        final Integer known = this.libraryIds.get(library);
        final int id = known == null ? this.walk(library) : known;
        return this.component[id];
    }

    /**
     * Returns a client node by the id {@link #of} gave.
     *
     * @param id the client id
     * @return the node
     */
    N client(final int id) {
        return this.clients.get(id);
    }

    /** Walks the library nodes not visited yet that a new root reaches, completing their components; returns its id. */
    private int walk(final N root) {
        final int rootId = this.libraryId(root);
        final IntStack stack = new IntStack();
        this.enter(rootId, stack);
        // The open frames: per frame the node and the position of its next library successor.
        final IntStack frames = new IntStack();
        final IntStack positions = new IntStack();
        frames.push(rootId);
        positions.push(0);
        while (frames.size > 0) {
            final int node = frames.peek();
            final int[] successors = this.librarySuccessors.get(node);
            final int position = positions.peek();
            if (position < successors.length) {
                positions.replaceTop(position + 1);
                final int next = successors[position];
                if (this.index[next] == UNSEEN) {
                    this.enter(next, stack);
                    frames.push(next);
                    positions.push(0);
                } else if (this.onStack.get(next)) {
                    this.low[node] = Math.min(this.low[node], this.index[next]);
                }
                continue;
            }
            frames.pop();
            positions.pop();
            if (frames.size > 0) {
                final int parent = frames.peek();
                this.low[parent] = Math.min(this.low[parent], this.low[node]);
            }
            if (this.low[node] == this.index[node]) {
                this.complete(node, stack);
            }
        }
        return rootId;
    }

    /** Gives a library node its id, unvisited: its index stays unseen until {@link #walk} enters it. */
    private int libraryId(final N node) {
        final Integer known = this.libraryIds.get(node);
        if (known != null) {
            return known;
        }
        final int id = this.libraryNodes.size();
        this.libraryIds.put(node, id);
        this.libraryNodes.add(node);
        this.grow(id + 1);
        this.index[id] = UNSEEN;
        this.component[id] = UNSEEN;
        this.librarySuccessors.add(NONE);
        this.clientSuccessors.add(NONE);
        return id;
    }

    /**
     * Enters a library node: gives it its index, puts it on the stack and reads its callees, library callees as library
     * ids and client callees as client ids.
     */
    private void enter(final int id, final IntStack stack) {
        this.index[id] = this.visited;
        this.low[id] = this.visited;
        this.visited++;
        this.onStack.set(id);
        stack.push(id);
        final IntStack library = new IntStack();
        final IntStack clientTargets = new IntStack();
        for (final N target : this.callees.apply(this.libraryNodes.get(id))) {
            if (this.client.test(target)) {
                clientTargets.push(this.clientId(target));
            } else {
                library.push(this.libraryId(target));
            }
        }
        this.librarySuccessors.set(id, library.toArray());
        this.clientSuccessors.set(id, clientTargets.toArray());
    }

    private int clientId(final N node) {
        final Integer known = this.clientIds.get(node);
        if (known != null) {
            return known;
        }
        final int id = this.clients.size();
        this.clientIds.put(node, id);
        this.clients.add(node);
        return id;
    }

    /** Pops the component whose root is {@code root} and computes its passages. */
    private void complete(final int root, final IntStack stack) {
        final int componentId = this.passages.size();
        final IntStack members = new IntStack();
        int member;
        do {
            member = stack.pop();
            this.onStack.clear(member);
            this.component[member] = componentId;
            members.push(member);
        } while (member != root);
        this.merge(componentId, members);
        for (int position = 0; position < members.size; position++) {
            this.librarySuccessors.set(members.values[position], NONE);
            this.clientSuccessors.set(members.values[position], NONE);
        }
    }

    /**
     * Records the passages of a completed component: its members' client callees and its successor components'
     * passages, the one successor set itself when the component adds nothing to it, and an equal set computed earlier
     * in place of a new one. Sets are told apart by the component that computed them first ({@link #owners}), so a
     * shared set is recognised without comparing its elements.
     */
    private void merge(final int componentId, final IntStack members) {
        final int marker = componentId + 1;
        if (this.stamp.length < this.clients.size()) {
            this.stamp = Arrays.copyOf(this.stamp, Math.max(this.clients.size(), this.stamp.length * 2));
        }
        int successorOwners = UNSEEN;
        boolean ownTargets = false;
        boolean incomplete = false;
        final IntStack merged = new IntStack();
        for (int position = 0; position < members.size; position++) {
            final int node = members.values[position];
            final int[] own = this.clientSuccessors.get(node);
            ownTargets |= own.length > 0;
            this.addAll(merged, own, marker);
            successorOwners = this.mergeSuccessors(node, componentId, successorOwners, merged, marker);
            if (!incomplete) {
                incomplete = this.reachesIncomplete(node, componentId)
                        || this.holdsUnresolved.test(this.libraryNodes.get(node));
            }
        }
        if (incomplete) {
            this.incompleteComponents.set(componentId);
        }
        if (!ownTargets && successorOwners >= 0) {
            this.passages.add(this.passages.get(successorOwners));
            this.owners.push(successorOwners);
            return;
        }
        final int[] result = merged.toArray();
        Arrays.sort(result);
        final int owner = this.computed.computeIfAbsent(new Passed(result), key -> componentId);
        this.passages.add(owner == componentId ? result : this.passages.get(owner));
        this.owners.push(owner);
    }

    /**
     * Merges the non-empty passage sets of a member's successor components outside its own component.
     *
     * @param mergedOwners the owners of the sets merged so far: {@link #UNSEEN} for none, the owner of the one set, or
     *     {@link #MANY}
     * @return the owners of the sets merged after this member, in the same form
     */
    private int mergeSuccessors(
            final int node, final int componentId, final int mergedOwners, final IntStack merged, final int marker) {
        int seen = mergedOwners;
        for (final int successor : this.librarySuccessors.get(node)) {
            final int other = this.component[successor];
            final int owner = other == componentId ? UNSEEN : this.owners.values[other];
            if (owner == UNSEEN || owner == seen || this.passages.get(other).length == 0) {
                continue;
            }
            seen = seen == UNSEEN ? owner : MANY;
            this.addAll(merged, this.passages.get(other), marker);
        }
        return seen;
    }

    /** Whether a member's library successor outside its own component lies in an incomplete component. */
    private boolean reachesIncomplete(final int node, final int componentId) {
        for (final int successor : this.librarySuccessors.get(node)) {
            final int other = this.component[successor];
            if (other != componentId && this.incompleteComponents.get(other)) {
                return true;
            }
        }
        return false;
    }

    private void addAll(final IntStack merged, final int[] targets, final int marker) {
        for (final int target : targets) {
            if (this.stamp[target] != marker) {
                this.stamp[target] = marker;
                merged.push(target);
            }
        }
    }

    private void grow(final int size) {
        if (size > this.index.length) {
            final int capacity = Math.max(size, this.index.length * 2);
            this.index = Arrays.copyOf(this.index, capacity);
            this.low = Arrays.copyOf(this.low, capacity);
            this.component = Arrays.copyOf(this.component, capacity);
        }
    }

    /** A growable stack of ints. */
    private static final class IntStack {

        private int[] values = new int[8];
        private int size;

        void push(final int value) {
            if (this.size == this.values.length) {
                this.values = Arrays.copyOf(this.values, this.size * 2);
            }
            this.values[this.size++] = value;
        }

        int pop() {
            return this.values[--this.size];
        }

        int peek() {
            return this.values[this.size - 1];
        }

        void replaceTop(final int value) {
            this.values[this.size - 1] = value;
        }

        int[] toArray() {
            return this.size == 0 ? NONE : Arrays.copyOf(this.values, this.size);
        }
    }

    /** A passage set as a key, equal to every set of the same client ids. */
    private static final class Passed {

        private final int[] clients;
        private final int hash;

        Passed(final int[] clients) {
            this.clients = clients;
            this.hash = Arrays.hashCode(clients);
        }

        @Override
        public boolean equals(final Object other) {
            return other instanceof Passed passed
                    && this.hash == passed.hash
                    && Arrays.equals(this.clients, passed.clients);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }
    }
}
