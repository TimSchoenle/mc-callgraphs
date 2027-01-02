package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class DigestStepTest {

    private static final String SUM = "0123456789abcdef0123456789abcdef";

    @Test
    void onlyLinesWithANameACountAndASumAreTold() {
        final String plugin = "flow/PLUGIN/ArrayModel$IRModel/ARRAY_LOAD 2520 " + SUM;
        final String rule = "put/INNER_ARRAY/- 83 " + SUM;

        assertEquals(
                List.of(plugin, rule),
                DigestStep.kinds(List.of(
                        plugin,
                        "a fault: a.b.C#d(La/b/E;)V 1 " + SUM,
                        rule,
                        "flow/PLUGIN/a.b.C 1 " + SUM,
                        "DIGEST " + SUM + SUM)));
    }
}
