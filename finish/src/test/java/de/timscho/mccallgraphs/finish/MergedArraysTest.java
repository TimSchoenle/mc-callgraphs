package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MergedArraysTest {
    private static final String ARRAY = "mock MergedReflectiveArray java.lang.Object[] at a/A#make()V[1@1]";

    @TempDir
    private Path folder;

    private Path objects = Path.of("");

    @BeforeEach
    void write() throws IOException {
        this.objects = Packed.write(
                this.folder.resolve("objects.txt.gz"),
                "# raw 3 objects x",
                "a.A\tnew a.A\t0",
                "java.lang.Object[]\t" + ARRAY + "\t0",
                "# end 2");
    }

    private void ask(final String... rows) throws IOException {
        MergedArrays.requireFit(Packed.write(this.folder.resolve("merged.txt.gz"), rows), this.objects);
    }

    @Test
    void takesAListThatFits() {
        assertThatCode(() -> this.ask("# merged 1", "L 0 2", " a.A[]", " a.B[]", "A 0 " + ARRAY, "# end 1 1"))
                .doesNotThrowAnyException();
    }

    @Test
    void refusesAnArrayWithoutItsRowAndARowWithoutItsArray() {
        assertThatThrownBy(() -> this.ask("# merged 1", "# end 0 0")).hasMessageContaining("1 merged arrays");
        assertThatThrownBy(() ->
                        this.ask("# merged 1", "L 0 1", " a.A[]", "A 0 " + ARRAY, "A 0 " + ARRAY + "2", "# end 1 2"))
                .hasMessageContaining("or others");
    }

    @Test
    void refusesADamagedList() {
        assertThatThrownBy(() -> this.ask("# merged 1", "L 0 2", " a.A[]", "A 0 " + ARRAY, "# end 1 1"))
                .hasMessageContaining("damaged");
        assertThatThrownBy(() -> this.ask("# merged 1", "L 0 1", " a.A[]", "A 0 " + ARRAY))
                .hasMessageContaining("cut off");
        assertThatThrownBy(() -> this.ask("# merged 1", "L 0 1", " a.A[]", "A 0 " + ARRAY, "# end 1 2"))
                .hasMessageContaining("damaged");
        assertThatThrownBy(() -> this.ask("# merged 2", "# end 0 0")).hasMessageContaining("another form");
    }
}
