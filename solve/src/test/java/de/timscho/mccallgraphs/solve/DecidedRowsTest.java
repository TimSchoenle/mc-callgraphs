package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** The rows of {@code decided.txt.gz} about service providers and upcalls, with names and for a run without the plug-in. */
class DecidedRowsTest {
    private final List<String> rows = new ArrayList<>();
    private final Map<String, Integer> found = new TreeMap<>();

    @Test
    void eachProviderLeftOutHasARow() {
        RawDecided.providers(set("fixture.Second", "fixture.First"), this.rows, this.found);

        assertThat(this.rows)
                .containsExactly("provider-left-out\t-\tfixture.Second", "provider-left-out\t-\tfixture.First");
        assertThat(this.found).containsExactly(Map.entry("provider-left-out", 2));
    }

    @Test
    void eachRefusedUpcallHasARow() {
        RawDecided.upcalls(set("fixture.Main#one()V 0"), this.rows, this.found);

        assertThat(this.rows).containsExactly("upcall-refused\t-\tfixture.Main#one()V 0");
        assertThat(this.found).containsExactly(Map.entry("upcall-refused", 1));
    }

    @Test
    void aPlugInThatDidNotRunIsOff() {
        RawDecided.providers(null, this.rows, this.found);
        RawDecided.upcalls(null, this.rows, this.found);

        assertThat(this.rows).containsExactly("provider-left-out\t-\toff", "upcall\t-\toff");
        assertThat(this.found).isEmpty();
    }

    private static Set<String> set(final String... texts) {
        return new LinkedHashSet<>(List.of(texts));
    }
}
