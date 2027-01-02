package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.WriterThreads.Part;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WriterThreadsTest {
    private static final String FACTS = RawFacts2.class.getName();
    private static final String MERGED = RawMergedArrays.class.getName();
    private static final String GRAPH = CallGraphDump.class.getName();

    @AfterEach
    void clear() {
        System.clearProperty(WriterThreads.ONE_THREAD);
        System.clearProperty(WriterThreads.FLOW_THREADS);
    }

    @Test
    void everyPartHasAThreadUnlessItIsNamed() {
        assertThat(Part.values()).allMatch(WriterThreads::isBeside);
        System.setProperty(WriterThreads.ONE_THREAD, "calls, reach");
        assertThat(WriterThreads.isBeside(Part.FACTS)).isTrue();
        assertThat(WriterThreads.isBeside(Part.CALLS)).isFalse();
        assertThat(WriterThreads.isBeside(Part.REACH)).isFalse();
    }

    @Test
    void aWordThatNamesNoPartIsRefused() {
        System.setProperty(WriterThreads.ONE_THREAD, "calls,flows");
        assertThatThrownBy(() -> WriterThreads.check(List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FLOWS");
    }

    @Test
    void theThreadsOfTheFlowsAreRefusedBeforeTheSolveUnlessThereAreOneToEight() {
        assertThat(WriterThreads.flows()).isBetween(1, 8);
        for (final String wrong : List.of("0", "9", "many")) {
            System.setProperty(WriterThreads.FLOW_THREADS, wrong);
            assertThatThrownBy(() -> WriterThreads.check(List.of()))
                    .as(wrong)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        System.setProperty(WriterThreads.FLOW_THREADS, "8");
        assertThat(WriterThreads.flows()).isEqualTo(8);
        assertThat(WriterThreads.packers(8)).isEqualTo(1);
    }

    /** Before the export who asks the solver for a call may make its entry, which two threads must not do at once. */
    @Test
    void theFlowsHaveOneThreadWithoutTheExport() {
        System.setProperty(WriterThreads.FLOW_THREADS, "8");
        assertThat(WriterThreads.flows(true)).isEqualTo(8);
        assertThat(WriterThreads.flows(false)).isEqualTo(1);
    }

    @Test
    void anOrderThatAllowsNoThreadIsRefusedUnlessNoneIsAskedFor() {
        final List<String> between = List.of(FACTS, MERGED, GRAPH);

        assertThatThrownBy(() -> WriterThreads.check(between))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REFUSED");
        assertThatThrownBy(() -> WriterThreads.check(List.of(GRAPH, FACTS))).isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> WriterThreads.check(List.of(MERGED, FACTS, GRAPH))).doesNotThrowAnyException();
        assertThatCode(() -> WriterThreads.check(List.of(FACTS, MERGED)))
                .as("no graph, nothing to run beside")
                .doesNotThrowAnyException();
        System.setProperty(WriterThreads.ONE_THREAD, "facts");
        assertThatCode(() -> WriterThreads.check(between)).doesNotThrowAnyException();
    }

    @Test
    void whatRanIsToldAndNotWhatWasAskedFor() {
        WriterThreads.check(List.of(MERGED, FACTS, GRAPH));
        assertThat(WriterThreads.told()).endsWith("had one of their own: [] | had none: [FACTS, CALLS, REACH]");

        WriterThreads.started(Part.REACH);

        assertThat(WriterThreads.told()).endsWith("had one of their own: [REACH] | had none: [FACTS, CALLS]");
    }
}
