package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The names of the variables plug-ins add: two solves reach a method with another counter, and both give one order. */
class HelperNamesTest {

    private static final int CALLS = 4;

    /** The places of a method's variables in the order of their names, if the counter stands at a number before it. */
    private static List<Integer> order(final int before, final Comparator<String> names) {
        return IntStream.range(0, CALLS)
                .boxed()
                .sorted(Comparator.comparing((Integer call) -> "%native-arraycopy-dest" + (before + 3 * call), names))
                .toList();
    }

    @Test
    void theCounterBeforeAMethodDoesNotChangeTheOrderOfItsVariables() {
        for (int before = 0; before < 12_000; before++) {
            assertThat(order(before, Comparator.comparing(HelperNames::sortable)))
                    .containsExactly(0, 1, 2, 3);
        }
    }

    /** What this class is for: as texts the same names stand in another order if the counter passes a power of ten. */
    @Test
    void asTextsTheNamesWouldFollowTheCounter() {
        assertThat(order(616, Comparator.naturalOrder())).containsExactly(0, 1, 2, 3);
        assertThat(order(95, Comparator.naturalOrder())).containsExactly(2, 3, 0, 1);
    }

    @Test
    void theRoleStillComesFirst() {
        assertThat(HelperNames.sortable("%native-arraycopy-dest1000"))
                .isLessThan(HelperNames.sortable("%native-arraycopy-src2"));
        assertThat(HelperNames.sortable("%none")).isEqualTo("%none");
    }
}
