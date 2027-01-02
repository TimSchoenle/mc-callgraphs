package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The comparison of the fields of one base's objects, and the property that turns the shared summaries on. */
class UnifiedFieldsTest {

    private final UnifiedFields<String, String> fields = new UnifiedFields<>();

    @AfterEach
    void clear() {
        System.clearProperty(UnifiedSummaries.PROPERTY);
    }

    @Test
    void acceptsObjectsOfOneBaseWithTheSameFields() {
        this.fields.check("method", List.of("a", "b"));
        assertThatCode(() -> this.fields.check("method", List.of("a", "b"))).doesNotThrowAnyException();
    }

    @Test
    void comparesEachBaseWithItsOwnObjects() {
        this.fields.check("method", List.of("a", "b"));
        assertThatCode(() -> this.fields.check("field", List.of("c", "d"))).doesNotThrowAnyException();
    }

    @Test
    void refusesAMissingAFurtherAnotherAndAReorderedField() {
        this.fields.check("method", List.of("a", "b"));
        for (final List<String> other :
                List.of(List.of("a"), List.of("a", "b", "c"), List.of("a", "c"), List.of("b", "a"))) {
            assertThatThrownBy(() -> this.fields.check("method", other))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("two objects of the base method have different fields");
        }
    }

    @Test
    void keepsTheFieldsItWasGiven() {
        final List<String> given = new ArrayList<>(List.of("a", "b"));
        this.fields.check("method", given);
        given.add("c");
        assertThatThrownBy(() -> this.fields.check("method", given)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theModelIsOffUnlessThePropertyAsksForIt() {
        assertThat(UnifiedSummaries.configured()).isNull();
        System.setProperty(UnifiedSummaries.PROPERTY, "off");
        assertThat(UnifiedSummaries.configured()).isNull();
        System.setProperty(UnifiedSummaries.PROPERTY, "on");
        assertThat(UnifiedSummaries.configured()).isNotNull().matches(model -> !model.verifies());
        System.setProperty(UnifiedSummaries.PROPERTY, "verify");
        assertThat(UnifiedSummaries.configured()).isNotNull().matches(UnifiedSummaries::verifies);
    }

    @Test
    void theFinishSaysWhenNothingWasVerified() {
        assertThat(finished("verify"))
                .containsExactly(
                        "unified summaries: mode verify, 0 shared links, 0 shared of 0 offers",
                        "unified summaries verified at 0 phase ends");
        assertThat(finished("on")).containsExactly("unified summaries: mode on");
    }

    private static List<String> finished(final String mode) {
        System.setProperty(UnifiedSummaries.PROPERTY, mode);
        final List<String> log = new ArrayList<>();
        Objects.requireNonNull(UnifiedSummaries.configured()).finish(log::add);
        return log;
    }

    @Test
    void anUnknownModeIsRefused() {
        System.setProperty(UnifiedSummaries.PROPERTY, "yes");
        assertThatThrownBy(UnifiedSummaries::configured)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(UnifiedSummaries.PROPERTY);
    }
}
