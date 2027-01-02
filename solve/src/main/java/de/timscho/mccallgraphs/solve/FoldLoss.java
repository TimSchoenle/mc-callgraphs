package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a premise took out of one method when the client jar was folded ({@link ClientSideFold}): the calls and
 * allocations that no longer stand there, because the code around them never runs or, for a call of the client-side
 * getter, because its answer is given. A test that has neither in its dead branch leaves nothing here.
 *
 * @param rule the premise, by its name in the key of the run
 * @param method the method key
 * @param names their names in the order of their texts
 */
record FoldLoss(String rule, String method, List<String> names) {

    /** The losses of a class, one per method that lost something, in the order of the method keys. */
    static List<FoldLoss> between(
            final String rule,
            final String type,
            final Map<String, BciIndex.Code> before,
            final Map<String, BciIndex.Code> after) {
        final List<FoldLoss> losses = new ArrayList<>();
        for (final String method : new TreeSet<>(before.keySet())) {
            final BciIndex.Code old = Objects.requireNonNull(before.get(method));
            final BciIndex.Code now = Objects.requireNonNull(after.get(method));
            final Set<String> lost = new TreeSet<>();
            missing(old.invokes(), now.invokes()).forEach(site -> lost.add("call " + site.key() + " at " + site.bci()));
            missing(old.allocations(), now.allocations())
                    .forEach(site -> lost.add("new " + site.key() + " at " + site.bci()));
            if (!lost.isEmpty()) {
                losses.add(new FoldLoss(rule, type + "#" + method, List.copyOf(lost)));
            }
        }
        return losses;
    }

    private static Set<BciIndex.Site> missing(final List<BciIndex.Site> before, final List<BciIndex.Site> after) {
        final Set<BciIndex.Site> missing = new HashSet<>(before);
        after.forEach(missing::remove);
        return missing;
    }
}
