package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link HandReadTables}: which rows of a table read by hand apply to a program. A row applies when its jar column names
 * the client of the program's release ({@code client@<release>}), the JDK ({@code jdk}) or one of the program's library
 * jars by its file name.
 */
class HandReadTablesTest {

    private static final Set<String> JARS =
            HandReadTables.jarNames("26.3", List.of(Path.of("cache", "a-1.jar"), Path.of("other", "b-2.jar")));

    @Test
    void theJarsOfAProgramAreItsReleasesClientTheJdkAndTheFileNamesOfItsLibraries() {
        assertThat(JARS).containsExactly("client@26.3", "jdk", "a-1.jar", "b-2.jar");
        assertThat(HandReadTables.client("26.1.2")).isEqualTo("client@26.1.2");
    }

    @Test
    void theOffsetTableNamesTheJarInItsFirstColumn() {
        final List<String> rows = List.of(
                "a-1.jar\tm\td\tr", "a-2.jar\tm\td\tr", "client@26.3\tm\td\tr", "b-2.jar\tm\td\tr", "jdk\tm\td\tr");

        assertThat(HandReadTables.applying(HandReadTables.Table.UNSAFE_OFFSET_USES, rows, JARS))
                .containsExactly(rows.get(0), rows.get(2), rows.get(3), rows.get(4));
    }

    @Test
    void theForeignTableNamesTheJarInItsSecondColumn() {
        final List<String> rows = List.of(
                "bind\ta-1.jar\tm\td\tr",
                "lookup\ta-2.jar\tm\td\tr",
                "lookup\tclient@26.3\tm\td\tr",
                "a-1.jar\tb-2.jar");

        assertThat(HandReadTables.applying(HandReadTables.Table.FOREIGN_USES, rows, JARS))
                .containsExactly(rows.get(0), rows.get(2), rows.get(3));
    }

    @Test
    void aClientRowAppliesToItsOwnReleaseOnly() {
        final List<String> rows = List.of(
                "lookup\tclient@26.2\tm\td\tr", "lookup\tclient@26.3\tm\td\tr", "lookup\tclient@26.3.1\tm\td\tr");

        assertThat(HandReadTables.applying(HandReadTables.Table.FOREIGN_USES, rows, JARS))
                .containsExactly(rows.get(1));
        assertThat(HandReadTables.applying(
                        HandReadTables.Table.FOREIGN_USES, rows, HandReadTables.jarNames("26.2", List.of())))
                .containsExactly(rows.get(0));
    }

    @Test
    void theUpcallTableNamesTheJarInItsFirstColumnAndItsReaderReadsEveryRegisteringMethod() {
        final List<String> upcalls = List.of(
                "jdk\tjava/lang/A#r(Ljava/lang/Object;)V\t0\tp/B#c()V\tnone\tx",
                "a-2.jar\tp/A#r(Ljava/lang/Object;)V\t0\tp/B#c()V\tnone\tx",
                "a-1.jar\tp/A#r(Ljava/lang/Object;)V\t0\tp/B#c()V\tnone\tx");

        assertThat(HandReadTables.applying(HandReadTables.Table.UPCALLS, upcalls, JARS))
                .containsExactly(upcalls.get(0), upcalls.get(2));
        assertThat(HandReadTables.crossValues(HandReadTables.Table.UPCALLS, upcalls))
                .as("the registering method of every row, each once")
                .containsExactly("java/lang/A#r(Ljava/lang/Object;)V", "p/A#r(Ljava/lang/Object;)V");
        assertThat(HandReadTables.crossValues(HandReadTables.Table.FOREIGN_USES, upcalls))
                .as("a table whose reader reads no column of other jars' rows")
                .isEmpty();
    }

    @Test
    void aShortRowAppliesSoItsReaderRefusesIt() {
        assertThat(HandReadTables.applying(HandReadTables.Table.FOREIGN_USES, List.of("bind"), JARS))
                .containsExactly("bind");
    }

    @Test
    void aRowThatNamesTheClientWithoutItsReleaseFailsEveryProgram() {
        for (final String client : List.of("client", "client@")) {
            assertThatThrownBy(() -> HandReadTables.keyLine(
                            HandReadTables.Table.UNSAFE_OFFSET_USES, client + "\tm\td\tr\n", JARS))
                    .as(client)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("without its release");
        }
    }

    @Test
    void aTableWithAHeaderReadsItAndRefusesACopyWithoutIt() throws IOException {
        final String row = "jdk\tjava/lang/A#r(Ljava/lang/Object;)V\t0\tp/B#c()V\tnone\tx";
        final String header = "jar\tregister\targument\tcallback\tat\tabout";

        assertThat(HandReadTables.rows(
                        HandReadTables.Table.UPCALLS,
                        new BufferedReader(new StringReader("# comment\n\n" + header + "\n" + row + "\n"))))
                .containsExactly(row);
        assertThatThrownBy(() -> HandReadTables.rows(
                        HandReadTables.Table.UPCALLS, new BufferedReader(new StringReader(row + "\n" + row + "\n"))))
                .as("a deleted header would otherwise drop the first row unseen")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is not its header");
        assertThat(HandReadTables.rows(
                        HandReadTables.Table.UNSAFE_OFFSET_USES,
                        new BufferedReader(new StringReader("lib.jar\tm\td\tr\n"))))
                .as("a table without a header")
                .containsExactly("lib.jar\tm\td\tr");
    }

    @Test
    void theRunsReleaseIsTheBuildsAndARunWithoutOneIsRefused() {
        final String release = HandReadTables.release();
        assertThat(release).isEqualTo("fixture");
        try {
            System.setProperty(CallGraphRun.RELEASE, " ");
            assertThatThrownBy(HandReadTables::release)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(CallGraphRun.RELEASE);
        } finally {
            System.setProperty(CallGraphRun.RELEASE, release);
        }
    }

    @Test
    void theRowsOfATableOnTheClassPathHaveNoCommentBlankOrHeaderLine() throws IOException {
        for (final HandReadTables.Table table : HandReadTables.Table.values()) {
            assertThat(HandReadTables.resourceRows(table))
                    .as(table.file())
                    .isNotEmpty()
                    .noneMatch(line -> line.isBlank() || line.startsWith("#") || line.startsWith("jar\tregister\t"));
        }
        assertThat(UpcallPlugin.rows())
                .hasSize(HandReadTables.resourceRows(HandReadTables.Table.UPCALLS)
                        .size());
    }
}
