package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class BciIndexTest {

    private static final List<BciIndex.Site> SITES =
            List.of(new BciIndex.Site(0, "a()V", 3), new BciIndex.Site(5, "b()V", 4), new BciIndex.Site(9, "a()V", -1));

    @Test
    void matchesTheNthSiteOfAKeyToTheNthInstruction() {
        assertThat(BciIndex.match("p/A#m()V", List.of("b()V", "a()V", "a()V"), new int[] {4, 3, 5}, SITES))
                .containsExactly(5, 0, 9);
    }

    @Test
    void failsOnASiteWithoutInstruction() {
        assertThatThrownBy(
                        () -> BciIndex.match("p/A#m()V", List.of("a()V", "a()V", "a()V"), new int[] {3, -1, -1}, SITES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("matches no invoke instruction");
        assertThatThrownBy(() -> BciIndex.match("p/A#m()V", List.of("c()V"), new int[] {-1}, SITES))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void failsOnAnInstructionWithoutSite() {
        // The second a()V instruction has no site: pairing would be guesswork, so the match fails.
        assertThatThrownBy(() -> BciIndex.match("p/A#m()V", List.of("b()V", "a()V"), new int[] {4, 3}, SITES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("p/A#m()V has 2 invoke instructions of a()V but 1 call sites");
    }

    @Test
    void failsWhenTheLinesDisagree() {
        assertThatThrownBy(() -> BciIndex.match("p/A#m()V", List.of("b()V"), new int[] {7}, SITES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("on line 7");
    }
}
