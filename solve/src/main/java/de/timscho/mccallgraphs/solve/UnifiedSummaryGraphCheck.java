package de.timscho.mccallgraphs.solve;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.MockPointer;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.PointerDescriptor;
import pascal.taie.analysis.pta.core.solver.Identity;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.core.solver.Transfer;
import pascal.taie.analysis.pta.core.solver.TypeFilter;
import pascal.taie.ir.exp.Var;

/**
 * Checks the pointer flow graph around the summaries of the objects that share their instance fields ({@link
 * UnifiedSummaries}): each base has one pair of summaries, no object has one beside its base's, and the edges into and
 * out of them are exactly those the accesses and the points-to sets give, with their transfers. Reads the edges of
 * every pointer once.
 */
final class UnifiedSummaryGraphCheck {

    /** The objects a variable of coarse accesses holds in a context, and the accesses. */
    record Arrival(Context context, Set<CSObj> objects, List<VarHandlePlugin.Coarse> accesses) {}

    /** The numbers of shared bases, of objects mapped to them, of summaries and of checked edges. */
    record Checked(int bases, int members, int summaries, long links) {}

    private final Solver solver;
    private final CSManager manager;
    private final BiFunction<CSObj, CSManager, List<Pointer>> contents;
    private final PointerDescriptor stored;
    private final PointerDescriptor loaded;
    private final Map<CSObj, Pointer> storedSummaries = new HashMap<>();
    private final Map<CSObj, Pointer> loadedSummaries = new HashMap<>();
    private final Set<Pointer> summaries = new HashSet<>();

    /** The targets each source must have among the edges that touch a summary, with their transfers. */
    private final Map<Pointer, Map<Pointer, Transfer>> expected = new HashMap<>();

    private long links;

    UnifiedSummaryGraphCheck(
            final Solver solver,
            final BiFunction<CSObj, CSManager, List<Pointer>> contents,
            final PointerDescriptor stored,
            final PointerDescriptor loaded) {
        this.solver = solver;
        this.manager = solver.getCSManager();
        this.contents = contents;
        this.stored = stored;
        this.loaded = loaded;
    }

    /**
     * Checks every pointer's edges.
     *
     * @throws IllegalStateException if a summary or an edge is missing, or one or a transfer is not expected
     */
    Checked check(final List<Arrival> arrivals) {
        final Set<CSObj> members = new HashSet<>();
        final Set<CSObj> bases = new HashSet<>();
        for (final Arrival arrival : arrivals) {
            for (final CSObj object : arrival.objects()) {
                final CSObj base = this.sharedBase(object);
                if (!base.equals(object)) {
                    members.add(object);
                    bases.add(base);
                }
            }
        }
        this.readSummaries(bases);
        for (final Arrival arrival : arrivals) {
            final Set<CSObj> reached = new HashSet<>();
            for (final CSObj object : arrival.objects()) {
                final CSObj base = this.sharedBase(object);
                if (bases.contains(base) && reached.add(base)) {
                    this.expect(base, this.contents.apply(object, this.manager), arrival);
                }
            }
        }
        Stream.concat(this.manager.pointers(), this.manager.mockPointers())
                .toList()
                .forEach(this::checkEdges);
        return new Checked(bases.size(), members.size(), this.summaries.size(), this.links);
    }

    /** The base that names an object's summaries; the object itself when it has no summary. */
    private CSObj sharedBase(final CSObj object) {
        final List<Pointer> held = this.contents.apply(object, this.manager);
        return held.size() > 1 ? UnifiedSummaries.baseOf(object, held) : object;
    }

    private void readSummaries(final Set<CSObj> bases) {
        for (final MockPointer pointer : this.manager.mockPointers().toList()) {
            final boolean store = pointer.getDescriptor().equals(this.stored);
            if ((!store && !pointer.getDescriptor().equals(this.loaded))
                    || !(pointer.getAllocation() instanceof CSObj object)) {
                continue;
            }
            if (bases.contains(object)) {
                (store ? this.storedSummaries : this.loadedSummaries).put(object, pointer);
                this.summaries.add(pointer);
            } else if (!this.sharedBase(object).equals(object)) {
                throw new IllegalStateException(
                        "unified summaries: " + pointer + " is a summary of an object beside its base's");
            }
        }
    }

    /** Expects the edges one base receives by the accesses of a variable in a context. */
    private void expect(final CSObj base, final List<Pointer> fields, final Arrival arrival) {
        for (final VarHandlePlugin.Coarse access : arrival.accesses()) {
            if (access.elementsOnly()) {
                continue;
            }
            for (final Var value : access.stored()) {
                final Pointer summary = existing(this.storedSummaries.get(base), base);
                this.edge(this.manager.getCSVar(arrival.context(), value), summary, Identity.INSTANCE);
                for (final Pointer field : fields) {
                    this.edge(summary, field, new TypeFilter(field.getType(), this.solver));
                }
            }
            final Var result = access.loaded();
            if (result != null) {
                final Pointer summary = existing(this.loadedSummaries.get(base), base);
                this.edge(
                        summary,
                        this.manager.getCSVar(arrival.context(), result),
                        new TypeFilter(result.getType(), this.solver));
                for (final Pointer field : fields) {
                    this.edge(field, summary, Identity.INSTANCE);
                }
            }
        }
    }

    private static Pointer existing(final @Nullable Pointer summary, final CSObj base) {
        if (summary == null) {
            throw new IllegalStateException("unified summaries: no summary of the base " + base);
        }
        return summary;
    }

    private void edge(final Pointer source, final Pointer target, final Transfer transfer) {
        this.expected.computeIfAbsent(source, key -> new HashMap<>()).put(target, transfer);
    }

    private void checkEdges(final Pointer source) {
        final Map<Pointer, Transfer> wanted = this.expected.getOrDefault(source, Map.of());
        final Set<Pointer> found = new HashSet<>();
        source.forEachOutTransfer((edge, target, transfer) -> {
            if (!this.summaries.contains(source) && !this.summaries.contains(target)) {
                return;
            }
            final Transfer expectedTransfer = wanted.get(target);
            if (expectedTransfer == null) {
                throw new IllegalStateException("unified summaries: unexpected edge " + source + " -> " + target);
            }
            if (!expectedTransfer.equals(transfer)) {
                throw new IllegalStateException("unified summaries: unexpected transfer " + source + " -> " + target);
            }
            found.add(target);
        });
        if (found.size() != wanted.size()) {
            throw new IllegalStateException(
                    "unified summaries: " + (wanted.size() - found.size()) + " missing edges of " + source);
        }
        this.links += found.size();
    }
}
