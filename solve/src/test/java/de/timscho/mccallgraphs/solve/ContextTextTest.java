package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.MergedObj;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.language.type.NullType;

/** The text of a context element that stands for a set of objects. */
class ContextTextTest {

    private static final Descriptor DESCRIPTOR = () -> "d";

    @Test
    void mergedObjectTextDoesNotDependOnTheOrderItsObjectsWereAdded() {
        // The allocation texts share one String hash, so the three objects share one hash bucket of the merged
        // object's set and its iteration follows the insertion order.
        final List<String> allocations = List.of("Aa", "BB", "C#");
        assertThat(allocations).extracting(String::hashCode).containsOnly("Aa".hashCode());
        final List<Obj> objects =
                allocations.stream().<Obj>map(ContextTextTest::mock).toList();

        final String forward = new ContextText().of(single(merged(objects)));
        final String backward = new ContextText().of(single(merged(objects.reversed())));

        assertThat(backward).isEqualTo(forward);
        final String type = NullType.NULL.getName();
        assertThat(forward)
                .containsSubsequence(
                        "mock d " + type + " at - Aa", "mock d " + type + " at - BB", "mock d " + type + " at - C#");
    }

    @Test
    void escapesWhatWouldBreakALineOrTheElementSeparator() {
        assertThat(ContextText.escape("a\tb\nc\rd\\e|f")).isEqualTo("a\\tb\\nc\\rd\\\\e\\|f");
    }

    private static MockObj mock(final String allocation) {
        return new MockObj(DESCRIPTOR, allocation, NullType.NULL, null, false);
    }

    private static MergedObj merged(final List<Obj> objects) {
        final MergedObj merged = new MergedObj(NullType.NULL, "merged");
        objects.forEach(merged::addRepresentedObj);
        return merged;
    }

    private static Context single(final Object element) {
        return new Context() {
            @Override
            public int getLength() {
                return 1;
            }

            @Override
            public Object getElementAt(final int index) {
                return element;
            }
        };
    }
}
