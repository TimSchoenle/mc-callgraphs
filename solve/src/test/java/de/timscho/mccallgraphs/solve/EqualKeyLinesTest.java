package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Two keys are compared with lines that are proven equal taken as one. */
class EqualKeyLinesTest {

    private static final String A = "solve-plugin a";
    private static final String B = "solve-plugin b";
    private static final String C = "solve-plugin c";

    @Test
    void withoutARowOnlyTheSameLineIsEqual() {
        final EqualKeyLines none = EqualKeyLines.of(List.of("# a comment", ""));

        assertThat(none.without(Set.of(A, B), Set.of(B))).containsExactly(A);
    }

    @Test
    void aRowMakesTheOldAndTheNewLineEqualInBothDirections() {
        final EqualKeyLines equal = EqualKeyLines.of(List.of(row(A, B)));

        assertThat(equal.without(Set.of(A), Set.of(B))).isEmpty();
        assertThat(equal.without(Set.of(B), Set.of(A))).isEmpty();
        assertThat(equal.without(Set.of(A), Set.of(C))).containsExactly(A);
    }

    @Test
    void rowsLeadOnToLaterRows() {
        final EqualKeyLines equal = EqualKeyLines.of(List.of(row(A, B), row(B, C)));

        assertThat(equal.without(Set.of(A), Set.of(C))).isEmpty();
    }

    @Test
    void aJarOfTheSolverIsTheSameWithAndWithoutItsGroup() {
        final EqualKeyLines none = EqualKeyLines.of(List.of());
        final String grouped = "taie org.ow2.asm:asm:9.10.1/asm-9.10.1.jar a";

        assertThat(none.without(Set.of(grouped), Set.of("taie asm-9.10.1.jar a")))
                .isEmpty();
        assertThat(none.without(Set.of("taie asm-9.10.1.jar a"), Set.of(grouped)))
                .isEmpty();
        assertThat(none.without(Set.of(grouped), Set.of("taie asm-9.10.1.jar b")))
                .containsExactly(grouped);
        assertThat(none.without(Set.of(grouped), Set.of("taie asm-9.10.2.jar a")))
                .containsExactly(grouped);
        assertThat(none.without(Set.of("lib g:a:1/a.jar a"), Set.of("lib a.jar a")))
                .as("a library of the program keeps its group")
                .containsExactly("lib g:a:1/a.jar a");
    }

    @Test
    void aRowCountsForTheLongFormToo() {
        final String old = "taie fork.jar a";
        final String now = "taie fork.jar b";
        final EqualKeyLines equal = EqualKeyLines.of(List.of(row(old, now).replaceFirst("solve-plugin", "taie")));

        assertThat(equal.without(Set.of("taie g:fork:1/fork.jar a"), Set.of(now)))
                .isEmpty();
        assertThat(equal.without(Set.of(now), Set.of("taie g:fork:1/fork.jar a")))
                .isEmpty();
    }

    @Test
    void aRowThatLeadsBackIsRefused() {
        final List<String> circle = List.of(row(A, B), row(B, A));
        final List<String> itself = List.of(row(A, A));

        assertThatThrownBy(() -> EqualKeyLines.of(circle)).hasMessageContaining("leads back");
        assertThatThrownBy(() -> EqualKeyLines.of(itself)).hasMessageContaining("leads back");
    }

    @Test
    void twoRowsForOneOldLineAreRefused() {
        final List<String> rows = List.of(row(A, B), row(A, C));

        assertThatThrownBy(() -> EqualKeyLines.of(rows)).hasMessageContaining("two rows");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "a note of a person", "Proof"})
    void aRowWithoutAProofProgramIsRefused(final String proof) {
        final List<String> rows = List.of(row(A, B, "renamed", proof));

        assertThatThrownBy(() -> EqualKeyLines.of(rows)).hasMessageContaining("not a complete row");
    }

    @Test
    void aRowWithoutAReasonIsRefused() {
        final List<String> rows = List.of(row(A, B, "", "a.b.Proof"));

        assertThatThrownBy(() -> EqualKeyLines.of(rows)).hasMessageContaining("not a complete row");
    }

    @Test
    void aRowAboutAnotherKindOfLineIsRefused() {
        final List<String> rows = List.of(row(A, B).replace("solve-plugin", "client"));

        assertThatThrownBy(() -> EqualKeyLines.of(rows)).hasMessageContaining("not a complete row");
    }

    @Test
    void theListOfTheModuleCanBeRead() {
        assertThatCode(EqualKeyLines::ofModule).doesNotThrowAnyException();
    }

    private static String row(final String old, final String now) {
        return row(old, now, "renamed", "a.b.Proof");
    }

    private static String row(final String old, final String now, final String reason, final String proof) {
        return String.join("\t", "solve-plugin", EqualKeyLines.digest(old), EqualKeyLines.digest(now), reason, proof);
    }
}
