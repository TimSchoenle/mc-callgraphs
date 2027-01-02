package de.timscho.mccallgraphs.solve.digest;

import de.timscho.mccallgraphs.solve.digest.FlowRows.Assignment;
import de.timscho.mccallgraphs.solve.digest.OtherFiles.Place;
import de.timscho.mccallgraphs.solve.digest.OtherFiles.Signature;
import de.timscho.mccallgraphs.solve.digest.Relay.Call;
import de.timscho.mccallgraphs.solve.digest.Relay.Hub;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Checks that every row at a hub follows from the other files, and that no row is missing that they ask for. Then hubs
 * say nothing of their own, and the digest may leave them out. The hubs of a call that stands in no body are opened into
 * plain flows instead, as no other file has the arguments of such a call.
 */
final class HubCheck {

    private final Path folder;
    private final FlowRows flows;
    private final OtherFiles others;
    private final Faults faults;

    private final Longs asked = new Longs();
    private final Set<Silent> silent = new HashSet<>();
    /** The returned variables that have a row at some hub, and how often one has none where its method has another. */
    private final Set<Long> returned = new HashSet<>();

    private final Map<Long, Integer> without = new HashMap<>();

    /**
     * A target that gives no row for what it returns.
     *
     * @param call the call
     * @param node the target
     */
    private record Silent(Call call, long node) {}

    HubCheck(final Path folder, final FlowRows flows, final Faults faults) {
        this.folder = folder;
        this.flows = flows;
        this.others = new OtherFiles(folder, flows.relays());
        this.faults = faults;
    }

    /** Checks all hubs; what is wrong goes to the faults. */
    void check() throws IOException {
        this.others.readCalls();
        this.others.readCode();
        final Map<Hub, Map<Integer, Relay>> hubs = new HashMap<>();
        for (final Relay relay : this.flows.relays()) {
            hubs.computeIfAbsent(relay.hub(), hub -> new HashMap<>()).put(relay.position(), relay);
        }
        for (final Map.Entry<Hub, Map<Integer, Relay>> hub : hubs.entrySet()) {
            this.hub(hub.getKey(), hub.getValue().values());
        }
        this.faults.add(
                "a returned variable without its row",
                this.without.entrySet().stream()
                        .filter(one -> this.returned.contains(one.getKey()))
                        .mapToLong(Map.Entry::getValue)
                        .sum());
        final HeldObjects held = new HeldObjects(this.folder, this.others.methods(), this.asked);
        this.silent(held);
        for (final Relay relay : this.flows.relays()) {
            if (!this.flows.isFiltered(relay)) {
                final Mark sources = held.union(this.flows.ends().sources(relay));
                this.faults.add(
                        "a relay that holds something else than its sources", sources.equals(relay.held()) ? 0 : 1);
            }
        }
    }

    private void hub(final Hub hub, final Iterable<Relay> relays) throws IOException {
        final @Nullable Place place = this.others.place(hub.call());
        final Set<Set<Integer>> contexts = new HashSet<>();
        for (final Relay relay : relays) {
            if (!hub.call().isAdded() && place == null) {
                this.faults.add("a hub at a statement that is no call", 1);
                continue;
            }
            Arrays.stream(this.flows.ends().sources(relay)).forEach(this.asked::add);
            contexts.add(
                    Arrays.stream(this.members(relay)).mapToObj(Spot::context).collect(Collectors.toUnmodifiableSet()));
            if (place == null) {
                this.added(hub, relay);
                this.open(relay);
            } else {
                this.inBody(hub, relay, place);
            }
        }
        if (!hub.call().isAdded() && place == null) {
            return;
        }
        this.faults.add("a context that uses some relays of a hub only", contexts.size() == 1 ? 0 : 1);
        final Set<Integer> all = new HashSet<>();
        contexts.forEach(all::addAll);
        this.faults.add(
                "a context without a call edge to each target",
                this.others.notLinked(hub.call(), all, this.flows.nodes(hub)));
    }

    /** The variables of the caller in the rows of a relay. */
    private long[] members(final Relay relay) {
        return relay.isResult()
                ? this.flows.ends().targets(relay)
                : this.flows.ends().sources(relay);
    }

    /** The variables of the targets in the rows of a relay. */
    private long[] callees(final Relay relay) {
        return relay.isResult()
                ? this.flows.ends().sources(relay)
                : this.flows.ends().targets(relay);
    }

    private void inBody(final Hub hub, final Relay relay, final Place place) throws IOException {
        final int position = relay.position();
        final List<Integer> arguments = place.arguments();
        final int own = relay.isResult() ? place.result() : position < arguments.size() ? arguments.get(position) : -1;
        this.faults.add(
                "a source or result that is not the one of the call",
                Arrays.stream(this.members(relay))
                        .filter(spot -> Spot.method(spot) != hub.call().caller() || Spot.variable(spot) != own)
                        .count());
        final Map<Long, Integer> there = new HashMap<>();
        Arrays.stream(this.callees(relay)).forEach(spot -> there.merge(spot, 1, Integer::sum));
        for (final long node : this.flows.nodes(hub)) {
            final Signature signature = this.others.signature(Spot.method(node));
            final List<Integer> parameters = signature.parameters();
            if (relay.isResult()) {
                this.results(hub.call(), node, signature.returned(), there);
            } else if (position < parameters.size() && parameters.size() == arguments.size()) {
                final @Nullable Integer rows = there.remove(at(node, parameters.get(position)));
                this.faults.add("a target without its row", rows != null && rows == 1 ? 0 : 1);
            }
        }
        this.faults.add("a row of a variable that is no parameter or returned one of a target", there.size());
    }

    private void results(
            final Call call, final long node, final List<Integer> variables, final Map<Long, Integer> there)
            throws IOException {
        final List<Long> missing = new ArrayList<>();
        final int method = Spot.method(node);
        final List<Integer> distinct = variables.stream().distinct().toList();
        for (final int variable : distinct) {
            if (there.remove(at(node, variable)) == null) {
                missing.add(Spot.of(method, variable, 0));
            } else {
                this.returned.add(Spot.of(method, variable, 0));
            }
        }
        if (missing.size() < distinct.size()) {
            missing.forEach(variable -> this.without.merge(variable, 1, Integer::sum));
        } else if (!distinct.isEmpty()) {
            this.silent.add(new Silent(call, node));
            for (final int variable : distinct) {
                this.asked.add(at(node, variable));
            }
        }
    }

    private static long at(final long node, final int variable) throws IOException {
        return Spot.of(Spot.method(node), variable, Spot.context(node));
    }

    private void added(final Hub hub, final Relay relay) throws IOException {
        this.faults.add(
                "a source or result that is not the one of the call",
                Arrays.stream(this.members(relay))
                        .filter(spot -> Spot.method(spot) != hub.call().caller())
                        .count());
        final Set<Long> known = Arrays.stream(this.flows.nodes(hub)).boxed().collect(Collectors.toUnmodifiableSet());
        long foreign = 0;
        for (final long spot : this.callees(relay)) {
            foreign += known.contains(at(spot, 0)) ? 0 : 1;
        }
        this.faults.add("a row of a variable of no target", foreign);
    }

    private void open(final Relay relay) {
        for (final long source : this.flows.ends().sources(relay)) {
            for (final long target : this.flows.ends().targets(relay)) {
                this.flows.addPassed(relay.isResult(), source, target);
            }
        }
    }

    /**
     * A target without a row for its result must have nothing to return, or give its argument back. Then a row says so,
     * or the caller's own code already assigns the argument to the result, as the solver writes one flow once.
     */
    private void silent(final HeldObjects held) throws IOException {
        final Set<Integer> showing = this.returned.stream().map(Spot::method).collect(Collectors.toUnmodifiableSet());
        for (final Silent one : this.silent) {
            final int method = Spot.method(one.node());
            boolean isFull = false;
            for (final int variable : this.others.signature(method).returned()) {
                isFull |= held.holdsSomething(at(one.node(), variable));
            }
            if (isFull && (showing.contains(method) || !this.givesBack(one.call()))) {
                this.faults.add("a target that returns objects and has no row for them", 1);
            }
        }
    }

    private boolean givesBack(final Call call) {
        final @Nullable Place place = this.others.place(call);
        return place != null
                && Stream.concat(Stream.of(place.base()), place.arguments().stream())
                        .map(argument -> new Assignment(call.caller(), argument, place.result()))
                        .anyMatch(one -> this.flows.isGivenBack(one) || this.others.isAssigned(one));
    }
}
