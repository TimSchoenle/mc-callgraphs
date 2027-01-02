package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The order of helper variables is that of the text of all they hold, which it never makes. */
class HelperOrderTest {

    /** The text whose order counts. */
    private static String text(final HelperOrder.Held<int[]> held) {
        final List<String> parts = new ArrayList<>();
        for (int at = 0; at < held.contexts().length; at++) {
            parts.add(held.contexts()[at] + Arrays.toString(held.sets()[at]));
        }
        Collections.sort(parts);
        return held.type() + " " + parts;
    }

    @Test
    void comparesAsTheTextOfEverythingHeldWould() {
        final Random random = new Random(139);
        final int[][] pool = new int[60][];
        for (int set = 0; set < pool.length; set++) {
            pool[set] = random.ints(random.nextInt(4), 0, set % 2 == 0 ? 13 : 130)
                    .distinct()
                    .sorted()
                    .toArray();
        }
        final List<HelperOrder.Held<int[]>> all = new ArrayList<>();
        for (int one = 0; one < 700; one++) {
            final int[] contexts = random.ints(random.nextInt(4), 0, 12)
                    .distinct()
                    .boxed()
                    .sorted(HelperOrder::byText)
                    .mapToInt(Integer::intValue)
                    .toArray();
            final int[][] sets = Arrays.stream(contexts)
                    .mapToObj(_ -> pool[random.nextInt(random.nextBoolean() ? 4 : pool.length)])
                    .toArray(int[][]::new);
            all.add(new HelperOrder.Held<>(List.of("a.B", "a.B[]", "a.Bc").get(random.nextInt(3)), contexts, sets));
        }
        final HelperOrder<int[]> order = new HelperOrder<>(set -> set);

        int equal = 0;
        for (final HelperOrder.Held<int[]> one : all) {
            for (final HelperOrder.Held<int[]> other : all) {
                final int expected = Integer.signum(text(one).compareTo(text(other)));
                assertThat(Integer.signum(order.compare(one, other)))
                        .as("%s against %s", text(one), text(other))
                        .isEqualTo(expected);
                equal += expected == 0 && one != other ? 1 : 0;
            }
        }
        assertThat(equal).as("different variables that hold the same").isPositive();
    }
}
