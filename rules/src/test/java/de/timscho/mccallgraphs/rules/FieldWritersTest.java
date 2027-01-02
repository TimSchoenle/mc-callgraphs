package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Who writes a field without a statement: every row into the field names a writer, and no row out of it. */
class FieldWritersTest {
    private static final String ASKED = "a/A#asked:Ljava/util/List;";
    private static final String OTHER = "a/A#other:Ljava/util/List;";
    private static final String WRITES = "a/A#writes()V";

    @TempDir
    private Path folder;

    private PlantedResult planted;

    @BeforeEach
    void plant() {
        this.planted = new PlantedResult(this.folder)
                .rows("fields", "a/A#free:I -", ASKED + " -", OTHER + " -")
                .rows("methods", WRITES + "\treached\t1")
                .rows("flows", "flow CLONE - OTHER v:0:0:0 f:2:1 -");
    }

    private Map<String, Set<String>> found() throws IOException {
        return FieldWriters.find(this.planted.write(), Set.of(ASKED, OTHER));
    }

    @Test
    void aVariableThatFlowsIntoAFieldNamesItsMethod() throws IOException {
        assertThat(this.found()).isEqualTo(Map.of(OTHER, Set.of(WRITES)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "of flow PLUGIN planted OTHER * f:1:1 -",
                "of filter * f:1:1 -",
                "flow PLUGIN planted INSTANCE_STORE v:0:0:0 f:1:1 -",
                "flow PLUGIN planted INSTANCE_STORE x:0 f:1:1 -",
                "flow CLONE - OTHER f:2:1 f:1:1 -",
                "flow CLONE - OTHER f:0:1 f:1:1 -",
                "put PLUGIN planted f:1:1 0",
                "left OTHER v:0:0:0 f:1:1"
            })
    void aRowIntoTheFieldNamesAWriter(final String row) throws IOException {
        this.planted.rows("flows", row);
        assertThat(this.found()).containsOnlyKeys(ASKED, OTHER);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "uses f:1:1 0",
                "flow GETTER_LOAD - INSTANCE_LOAD f:1:1 v:0:0:0 -",
                "flows PLUGIN planted OTHER f:1:1 0 -",
                "filter f:1:1 v:0:0:0 -",
                "flow CLONE - OTHER v:0:0:0 f:11:1 -",
                "set 4 f:1:1"
            })
    void aRowOutOfTheFieldNamesNobody(final String row) throws IOException {
        this.planted.rows("flows", row);
        assertThat(this.found()).containsOnlyKeys(OTHER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gives x:1 x:2", "flowing x:1 x:2", "of gives x:1 f:1:1"})
    void aRowOfAnUnknownKindIsRefused(final String row) {
        this.planted.rows("flows", row);
        assertThatThrownBy(this::found).isInstanceOf(IOException.class).hasMessageContaining("does not know");
    }
}
