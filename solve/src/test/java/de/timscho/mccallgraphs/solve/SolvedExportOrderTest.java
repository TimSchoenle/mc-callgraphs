package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.NullType;

/** The export's id order of objects and contexts: content based, total, and refused when two elements tie. */
final class SolvedExportOrderTest {

    @Test
    void objectOrderDoesNotDependOnTheOrderTheObjectsWereMet() {
        final List<Obj> objects = new ArrayList<>();
        for (final String descriptor : List.of("entry", "lambda")) {
            for (final String allocation : List.of("c", "a", "b", "a\tb")) {
                objects.add(new MockObj(() -> descriptor, allocation, NullType.NULL, null, false));
            }
        }
        final List<Obj> expected = sorted(objects);
        for (int seed = 0; seed < 16; seed++) {
            final List<Obj> shuffled = new ArrayList<>(objects);
            Collections.shuffle(shuffled, new Random(seed));
            assertThat(sorted(shuffled)).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void mocksOfOneAllocationThatDifferInTheirDescriptorHaveDistinctKeys() {
        final Descriptor entry = () -> "entry";
        final Descriptor lambda = () -> "lambda";
        assertThat(SolvedExport.objectKey(
                        new MockObj(entry, "site", NullType.NULL, null, false),
                        SolvedExportOrderTest::noMethod,
                        SolvedExportOrderTest::noCall,
                        ContextText.IR_INDEXES))
                .isNotEqualTo(SolvedExport.objectKey(
                        new MockObj(lambda, "site", NullType.NULL, null, false),
                        SolvedExportOrderTest::noMethod,
                        SolvedExportOrderTest::noCall,
                        ContextText.IR_INDEXES));
    }

    @Test
    void aMockWhoseAllocationHasOnlyAnIdentityTextIsRefused() {
        final MockObj mock = new MockObj(() -> "entry", new Object(), NullType.NULL, null, false);
        assertThatThrownBy(() -> SolvedExport.objectKey(
                        mock, SolvedExportOrderTest::noMethod, SolvedExportOrderTest::noCall, ContextText.IR_INDEXES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no deterministic");
    }

    @Test
    void twoDistinctElementsWithOneKeyAreRefused() {
        final Obj first = new MockObj(() -> "entry", "site", NullType.NULL, null, false);
        final Obj second = new MockObj(() -> "entry", "site", NullType.NULL, null, false);
        assertThatThrownBy(() -> SolvedExport.sortedByKey(List.of(first, second), object -> "same", "objects"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("two objects share the key same");
    }

    private static String noMethod(final JMethod method) {
        throw new AssertionError("no object of this test has a container: " + method);
    }

    private static int noCall(final Invoke call) {
        throw new AssertionError("no object of this test is allocated by a call: " + call);
    }

    private static List<Obj> sorted(final List<Obj> objects) {
        return SolvedExport.sortedByKey(
                objects,
                object -> SolvedExport.objectKey(
                        object, SolvedExportOrderTest::noMethod, SolvedExportOrderTest::noCall, ContextText.IR_INDEXES),
                "objects");
    }
}
