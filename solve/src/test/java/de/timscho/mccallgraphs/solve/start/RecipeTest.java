package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.timscho.mccallgraphs.solve.start.Recipe.Part;
import de.timscho.mccallgraphs.solve.start.Recipe.Row;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A recipe with a hole is refused, and every difference that matters is found. */
class RecipeTest {

    private static final Set<Part> COMPARED = EnumSet.complementOf(EnumSet.of(Part.MACHINE));
    private static final String SUM = "a".repeat(64);
    private static final Row INPUT =
            new Row(Part.INPUT, "CLIENT client", "-", "7", "b".repeat(40), SUM, "https://example.org/a.jar");
    private static final Row OPTION = Row.value(Part.OPTION, "one", "true");
    private static final Row MACHINE = Row.value(Part.MACHINE, "run", "ended well after 3 s");

    @TempDir
    private Path folder;

    private static Recipe recipe(final Row... changed) {
        final List<Row> rows = new ArrayList<>(List.of(
                Row.value(Part.RECIPE, "form", Recipe.FORM),
                INPUT,
                new Row(Part.JAVA, "solver", "x 25", "7", "-", SUM, "https://example.org/java.tar.gz"),
                Row.value(Part.SOURCE, "tai-e", "c"),
                new Row(Part.SOLVER, "solve.jar", "-", "7", "-", SUM, "-"),
                OPTION,
                new Row(Part.FILE, "profile.properties", "-", "7", "-", SUM, "-"),
                Row.value(Part.COMMAND, "001", "-Xmx12g"),
                Row.value(Part.RESULT, "calls", SUM),
                MACHINE));
        for (final Row row : changed) {
            rows.replaceAll(one -> one.part() == row.part() && one.name().equals(row.name()) ? row : one);
        }
        return new Recipe(rows);
    }

    @Test
    void whatIsWrittenIsRead() throws IOException, RefusedException {
        final Path file = this.folder.resolve("recipe.tsv");
        recipe().write(file);
        assertEquals(recipe(), Recipe.read(file));
        assertEquals("true", Recipe.read(file).value(Part.OPTION, "one"));
    }

    @Test
    void aChangedByteInAnInputIsFound() {
        final Row other = new Row(Part.INPUT, INPUT.name(), "-", "7", INPUT.sha1(), "d".repeat(64), INPUT.address());
        assertEquals(2, recipe().differences(recipe(other), COMPARED).size());
    }

    @Test
    void aChangedOptionIsFound() {
        assertEquals(
                2,
                recipe().differences(recipe(Row.value(Part.OPTION, "one", "false")), COMPARED)
                        .size());
    }

    @Test
    void anOptionTheOtherRunDoesNotHaveIsFound() {
        final List<Row> rows = new ArrayList<>(recipe().rows());
        rows.remove(OPTION);
        assertEquals(1, recipe().differences(new Recipe(rows), COMPARED).size());
        assertEquals(1, new Recipe(rows).differences(recipe(), COMPARED).size());
    }

    @Test
    void anotherOrderIsFound() {
        assertEquals(
                1,
                recipe().differences(new Recipe(recipe().rows().reversed()), COMPARED)
                        .size());
    }

    @Test
    void theMachineMayDiffer() {
        assertTrue(recipe().differences(recipe(Row.value(Part.MACHINE, "run", "ended well after 9 s")), COMPARED)
                .isEmpty());
    }

    @Test
    void aMissingAddressIsRefused() {
        final Row without = new Row(Part.INPUT, INPUT.name(), "-", "7", INPUT.sha1(), SUM, "-");
        assertThrows(RefusedException.class, () -> recipe(without).write(this.folder.resolve("recipe.tsv")));
    }

    @Test
    void aMissingPartIsRefused() {
        final List<Row> rows = new ArrayList<>(recipe().rows());
        rows.removeIf(row -> row.part() == Part.SOLVER);
        assertThrows(RefusedException.class, () -> new Recipe(rows).write(this.folder.resolve("recipe.tsv")));
    }
}
