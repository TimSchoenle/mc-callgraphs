package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A file that was cut off or changed is refused and not read as a smaller one. */
class FilesTest {
    @TempDir
    private Path folder;

    private PlantedResult planted() {
        return new PlantedResult(this.folder)
                .method(
                        "a/A#one()V",
                        "s- this=-1 params=[] returns=[] numbers=[]",
                        "R 0@0 1 -1",
                        "H 0 1 0 java.lang.Error")
                .holds("a/A#one()V", 1, 0, 200, 40_000);
    }

    @Test
    void wholeFilesAreRead() throws IOException {
        final RawResult raw = this.planted().write();
        assertThat(raw.code().size()).isOne();
        assertThat(raw.head()).containsExactly("#", "raw", "3", "code", PlantedResult.RUN);
        assertThat(raw.setsOf(Set.of(new Place("a/A#one()V", 1)))).containsOnlyKeys(0);
        assertThat(raw.members(Set.of(0)).get(0)).containsExactly(0, 200, 40_000);
        assertThatThrownBy(() -> raw.members(Set.of(7))).isInstanceOf(IOException.class);
    }

    @Test
    void textWithoutItsLastRowOrWithAnotherCountIsRefused() throws IOException {
        final PlantedResult planted = this.planted();
        final RawResult raw = planted.write();
        planted.text("starts", List.of("a/A#one()V\t0"));
        assertThatThrownBy(raw::starts).isInstanceOf(IOException.class);
        planted.text("starts", List.of("a/A#one()V\t0", "# end 2"));
        assertThatThrownBy(raw::starts).isInstanceOf(IOException.class);
        planted.text("starts", List.of("# end 0", "a/A#one()V\t0"));
        assertThatThrownBy(raw::starts).isInstanceOf(IOException.class);
    }

    @Test
    void codeWithAnotherCountOrWithoutItsLastPartIsRefused() throws IOException {
        final PlantedResult planted = this.planted();
        final List<String> method = List.of("M a/A#one()V s- this=-1 params=[] returns=[]", "R 0@0 1 -1");
        for (final String end : List.of("# end 1 2 last", "# end 2 1 last", "# end 1 1 next")) {
            final RawResult raw = planted.write();
            planted.text("code", List.of(method.get(0), method.get(1), end));
            assertThatThrownBy(raw::code).as(end).isInstanceOf(IOException.class);
        }
    }

    @Test
    void numbersThatAreCutOffAreRefused() throws IOException {
        final RawResult raw = this.planted().write();
        Files.copy(this.folder.resolve("sets.bin.gz"), this.folder.resolve("kept"));
        Files.delete(this.folder.resolve("sets.bin.gz"));
        Files.copy(this.folder.resolve("variables.bin.gz"), this.folder.resolve("sets.bin.gz"));
        assertThatThrownBy(() -> raw.members(Set.of(0))).isInstanceOf(IOException.class);
    }
}
