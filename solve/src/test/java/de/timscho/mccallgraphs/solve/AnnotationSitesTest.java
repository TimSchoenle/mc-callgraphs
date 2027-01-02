package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pascal.taie.language.annotation.Annotation;

/** The element text of an annotation instance: one per instance, the byte-smallest when elements share it. */
final class AnnotationSitesTest {

    @Test
    void anAnnotationThatSeveralElementsShareKeepsTheByteSmallestElementTextInEitherOrder() {
        final Annotation shared = new Annotation("fixture.Tag", Map.of());
        final IdentityHashMap<Annotation, String> forward = new IdentityHashMap<>();
        AnnotationSites.attach(forward, List.of(shared), "method b");
        AnnotationSites.attach(forward, List.of(shared), "class a");
        final IdentityHashMap<Annotation, String> backward = new IdentityHashMap<>();
        AnnotationSites.attach(backward, List.of(shared), "class a");
        AnnotationSites.attach(backward, List.of(shared), "method b");

        assertThat(forward).containsExactly(Map.entry(shared, "class a"));
        assertThat(backward).containsExactly(Map.entry(shared, "class a"));
    }

    @Test
    void twoEqualAnnotationsOfTwoElementsKeepTheirOwnElementTexts() {
        final Annotation first = new Annotation("fixture.Tag", Map.of());
        final Annotation second = new Annotation("fixture.Tag", Map.of());
        final IdentityHashMap<Annotation, String> sites = new IdentityHashMap<>();
        AnnotationSites.attach(sites, List.of(first), "parameter 0 of fixture/A#m(I)V");
        AnnotationSites.attach(sites, List.of(second), "parameter 0 of fixture/B#m(I)V");

        assertThat(first).hasToString(second.toString());
        assertThat(sites.get(first)).isEqualTo("parameter 0 of fixture/A#m(I)V");
        assertThat(sites.get(second)).isEqualTo("parameter 0 of fixture/B#m(I)V");
    }
}
