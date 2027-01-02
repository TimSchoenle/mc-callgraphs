package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AccessorsTest {
    private static final String KEPT = "a/Kept#size()I";
    private static final String OTHER = "a/Other#size()J";
    private static final String INTEGER = "java/lang/Integer#valueOf(I)Ljava/lang/Integer;";
    private static final String LONG = "java/lang/Long#valueOf(J)Ljava/lang/Long;";
    private static final Set<String> RECORDS = Set.of("a/Kept");

    @Test
    void theBoxingOfWhatAKeptRecordAnswersStays() throws StandsDownException {
        assertThat(Accessors.staying(Set.of(KEPT, OTHER, INTEGER, LONG), RECORDS))
                .containsOnly(KEPT, INTEGER);
    }

    @Test
    void withoutAPrimitiveAnswerNoBoxingStays() throws StandsDownException {
        final String name = "a/Kept#name()Ljava/lang/String;";
        assertThat(Accessors.staying(Set.of(name, INTEGER), RECORDS)).containsOnly(name);
    }

    @Test
    void theCallOfInvokeItselfAlwaysStays() throws StandsDownException {
        final String invoke =
                "java/lang/reflect/Method#invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;";
        assertThat(Accessors.staying(Set.of(invoke, OTHER, LONG), RECORDS)).containsOnly(invoke);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a/Kept#with(I)La/Kept;",
                "java/lang/Integer#valueOf(Ljava/lang/String;)Ljava/lang/Integer;",
                "java/lang/Integer#valueOf(J)Ljava/lang/Integer"
            })
    void aTargetOfAnotherKindIsRefused(final String strange) {
        assertThatThrownBy(() -> Accessors.staying(Set.of(KEPT, strange), RECORDS))
                .isInstanceOf(StandsDownException.class);
    }
}
