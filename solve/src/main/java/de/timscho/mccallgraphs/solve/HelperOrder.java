package de.timscho.mccallgraphs.solve;

import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.function.Function;

/**
 * The order of the helper variables of a method: by type, then by what they hold in each context, as the order of the text {@code <type> [<context>[<object>, ...], ...]}, the contexts in the order
 * of their own texts. That text is never made: two variables differ early, mostly in their type or first context, and what they hold in the same shared set needs no look at all.
 *
 * @param <S> a set of objects; the same instance holds the same objects
 */
final class HelperOrder<S> implements Comparator<HelperOrder.Held<S>> {
    /** What a variable holds: its filled contexts in the order of {@link #byText}, and the set in each. */
    static final class Held<S> {
        private final String type;
        private final int[] contexts;
        private final S[] sets;

        Held(final String type, final int[] contexts, final S[] sets) {
            this.type = type;
            this.contexts = contexts;
            this.sets = sets;
        }

        String type() {
            return this.type;
        }

        int[] contexts() {
            return this.contexts;
        }

        S[] sets() {
            return this.sets;
        }
    }

    private final Function<S, int[]> sorted;
    private final IdentityHashMap<S, int[]> known = new IdentityHashMap<>();

    /**
     * Creates the order for one method; the numbers of a set are kept as long as it is.
     *
     * @param sorted the numbers of a set's objects, ascending
     */
    HelperOrder(final Function<S, int[]> sorted) {
        this.sorted = sorted;
    }

    @Override
    public int compare(final Held<S> one, final Held<S> other) {
        final int type = (one.type + " ").compareTo(other.type + " ");
        if (type != 0) {
            return type;
        }
        final int common = Math.min(one.contexts.length, other.contexts.length);
        for (int at = 0; at < common; at++) {
            final int context = byText(one.contexts[at], other.contexts[at]);
            if (context != 0) {
                return context;
            }
            final S set = one.sets[at];
            if (set != other.sets[at]) {
                final int content = numbers(this.numbersOf(set), this.numbersOf(other.sets[at]));
                if (content != 0) {
                    return content;
                }
            }
        }
        return Integer.compare(end(one, common), end(other, common));
    }

    /** What follows: the closing bracket, or a comma or a first digit, which both stand before it. */
    private static int end(final Held<?> held, final int common) {
        return held.contexts.length == common ? 1 : 0;
    }

    private int[] numbersOf(final S set) {
        return this.known.computeIfAbsent(set, this.sorted);
    }

    /**
     * Compares two contexts as the texts {@code <number>[}, whose order is that of the contexts of a variable.
     *
     * @param one a context
     * @param other a context
     * @return the order of the texts
     */
    static int byText(final int one, final int other) {
        return one == other ? 0 : (one + "[").compareTo(other + "[");
    }

    /**
     * Compares two sets as {@link Arrays#toString(int[])} of them would be.
     *
     * @param one numbers
     * @param other numbers
     * @return the order of the texts
     */
    static int numbers(final int[] one, final int[] other) {
        final int at = Arrays.mismatch(one, other);
        if (at < 0) {
            return 0;
        }
        if (one.length == 0 || other.length == 0) {
            return one.length == 0 ? 1 : -1; // "[]" against "[<digit>"
        }
        if (at == one.length || at == other.length) {
            return at == one.length ? 1 : -1; // the shorter goes on with "]", the longer with ","
        }
        return part(one, at).compareTo(part(other, at));
    }

    private static String part(final int[] of, final int at) {
        return of[at] + (at + 1 < of.length ? "," : "]");
    }
}
