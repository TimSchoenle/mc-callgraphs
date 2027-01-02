package de.timscho.mccallgraphs.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import pascal.taie.analysis.graph.callgraph.CallKind;

/** The numbers that stand in stored results. Another number makes every stored result unreadable or, worse, read wrongly. */
final class StoredNumbersTest {
    @Test
    void theCallKindsKeepTheirNumbers() {
        assertEquals(
                Map.of(
                        CallKind.INTERFACE, 0,
                        CallKind.VIRTUAL, 1,
                        CallKind.SPECIAL, 2,
                        CallKind.STATIC, 3,
                        CallKind.DYNAMIC, 4,
                        CallKind.OTHER, 5),
                Arrays.stream(CallKind.values()).collect(Collectors.toMap(kind -> kind, CallKinds::number)));
    }

    @Test
    void aStoredNumberIsReadAsTheKindThatWroteIt() {
        for (final CallKind kind : CallKind.values()) {
            assertEquals(kind, CallKinds.of(CallKinds.number(kind)));
        }
        assertThrows(IllegalArgumentException.class, () -> CallKinds.of(6));
    }

    @Test
    void theObjectKindsKeepTheirNumbers() {
        assertEquals(
                Map.of(
                        SolvedGraph.ObjectKind.NEW, 0,
                        SolvedGraph.ObjectKind.MOCK, 1,
                        SolvedGraph.ObjectKind.MERGED, 2,
                        SolvedGraph.ObjectKind.OTHER, 3),
                Arrays.stream(SolvedGraph.ObjectKind.values())
                        .collect(Collectors.toMap(kind -> kind, SolvedGraph.ObjectKind::number)));
    }

    /** Not stored: the census counts into an array of as many places as there are categories. */
    @Test
    void theCategoriesOfTheCensusFillAnArrayWithoutGaps() {
        final List<PointerCensusPlugin.Category> categories = PointerCensusPlugin.Category.VALUES;
        assertEquals(
                IntStream.range(0, categories.size()).boxed().toList(),
                categories.stream().map(PointerCensusPlugin.Category::number).toList());
    }
}
