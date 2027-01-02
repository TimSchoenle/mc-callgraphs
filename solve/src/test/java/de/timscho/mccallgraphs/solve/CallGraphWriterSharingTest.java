package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.StringJoiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Passage lists shared between sites and contexts, repeated direct targets, and the streamed files. */
class CallGraphWriterSharingTest {

    private static final String RUN = "p/A#run()V";
    private static final String GO_B = "p/B#go()V";
    private static final String GO_C = "p/C#go()V";
    private static final String GO_D = "p/D#go()V";
    private static final String EACH = "java/util/List#forEach(Ljava/util/function/Consumer;)V";
    private static final List<String> KEY = List.of("client 00");

    @TempDir
    Path root;

    /**
     * A context-sensitive graph whose caller contexts are added against their byte order, with one passage list
     * shared by two sites in two contexts and a list of the same size but other nodes at a third site.
     */
    private static CallGraphWriter shared() {
        final List<CallGraphWriter.Node> shared =
                List.of(CallGraphWriter.node(GO_C, "[c]"), CallGraphWriter.node(GO_B, "[b]"));
        final List<CallGraphWriter.Node> other =
                List.of(CallGraphWriter.node(GO_D, "[b]"), CallGraphWriter.node(GO_B, "[c]"));
        final CallGraphWriter writer = new CallGraphWriter(true);
        for (final String context : List.of("[z]", "[a]")) {
            writer.addEdge(RUN, context, 2, EACH, "[]");
            writer.addPassages(RUN, context, 2, shared);
            writer.addEdge(RUN, context, 7, EACH, "[]");
            writer.addPassages(RUN, context, 7, shared);
            writer.addPassages(RUN, context, 9, other);
            writer.addPassages(RUN, context, 9, other);
        }
        return writer;
    }

    @Test
    void aSharedPassageListRendersTheSameAtEverySiteAndContextAndAnotherListDiffers() {
        final NavigableMap<String, String> files = shared().render(KEY);

        // Names: EACH 0, RUN 1, GO_B 2, GO_C 3, GO_D 4; contexts: [] 0, [a] 1, [b] 2, [c] 3, [z] 4.
        final String column = "2:0@0;2~0;7:0@0;7~0;9~1";
        assertThat(files.get("b.txt"))
                .as("rows by caller context id, the shared set 0 at sites 2 and 7, the other set 1 at site 9")
                .isEqualTo("1@1\t" + column + "\n1@4\t" + column + "\n");
        assertThat(files.get(CallGraphWriter.PASSAGES))
                .as("each set once, numbered in the order the rows first name it")
                .isEqualTo("2@2,3@3\n2@3,4@2\n");
        assertThat(files.get("summary.txt"))
                .contains(
                        "callers 2\n",
                        "contexts 5\n",
                        "sites 6\n",
                        "edges 4\n",
                        "passage-edges 12\n",
                        "passage-sets 2\n");
    }

    @Test
    void sitesOfOneMergedSetShareItsLineAndTheTextStaysSmall() {
        final List<CallGraphWriter.Node> wide = new ArrayList<>();
        for (int index = 0; index < 200; index++) {
            wide.add(CallGraphWriter.node("q/T" + index + "#go()V"));
        }
        final List<CallGraphWriter.Node> half = List.copyOf(wide.subList(0, 100));
        final List<CallGraphWriter.Node> rest = List.copyOf(wide.subList(100, 200));
        final CallGraphWriter writer = new CallGraphWriter();
        for (int bci = 0; bci < 300; bci++) {
            if (bci % 2 == 0) {
                writer.addPassages(RUN, bci, wide);
            } else {
                // Two lists whose union is the wide list: the same set as the even sites.
                writer.addPassages(RUN, bci, half);
                writer.addPassages(RUN, bci, rest);
            }
        }

        final NavigableMap<String, String> files = writer.render(KEY);

        final String sets = files.getOrDefault(CallGraphWriter.PASSAGES, "");
        assertThat(sets.lines()).as("one set").hasSize(1);
        assertThat(files.get("summary.txt")).contains("sites 300\n", "passage-edges 60000\n", "passage-sets 1\n");
        final long tabled = files.entrySet().stream()
                .filter(file -> file.getKey().matches("[0-9a-f]\\.txt|passages\\.txt"))
                .mapToLong(file -> file.getValue().getBytes(StandardCharsets.UTF_8).length)
                .sum();
        final long inline = 300L * sets.strip().length();
        assertThat(tabled)
                .as("the rows and the set table against the passage text alone of format 4")
                .isLessThan(inline / 50);
    }

    @Test
    void aSiteListsEachDirectTargetOnceHoweverOftenItIsAdded() {
        final CallGraphWriter writer = new CallGraphWriter();
        final List<String> callees = new ArrayList<>();
        for (int index = 0; index < 40; index++) {
            callees.add("q/T" + (char) ('A' + index) + "#go()V");
        }
        for (int round = 0; round < 3; round++) {
            for (int index = 0; index < callees.size(); index++) {
                writer.addEdge(RUN, 5, callees.get((index * 7 + round) % callees.size()));
            }
        }

        final NavigableMap<String, String> files = writer.render(KEY);

        // Names: RUN 0, then the callees 1 to 40 in the order of their last letter.
        final StringJoiner ids = new StringJoiner(",", "0\t5:", "\n");
        for (int id = 1; id <= 40; id++) {
            ids.add(Integer.toString(id));
        }
        assertThat(files.get("b.txt")).isEqualTo(ids.toString());
        assertThat(files.get("summary.txt")).contains("sites 1\n", "edges 40\n");
    }

    @Test
    void aPassageListAddedAgainAndMergedWithAnotherCountsEachNodeOnce() {
        final List<CallGraphWriter.Node> first = List.of(CallGraphWriter.node(GO_B), CallGraphWriter.node(GO_D));
        final List<CallGraphWriter.Node> second = List.of(CallGraphWriter.node(GO_C), CallGraphWriter.node(GO_D));
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addPassages(RUN, 3, first);
        writer.addPassages(RUN, 3, second);
        writer.addPassages(RUN, 3, first);

        final NavigableMap<String, String> files = writer.render(KEY);

        // Names: RUN 0, GO_B 1, GO_C 2, GO_D 3.
        assertThat(files.get("b.txt")).isEqualTo("0\t3~0\n");
        assertThat(files.get(CallGraphWriter.PASSAGES)).isEqualTo("1,2,3\n");
        assertThat(files.get("summary.txt")).contains("passage-edges 3\n");
    }

    @Test
    void aSinglePassageListWithARepeatedNodeListsItOnceAndRendersAgainUnchanged() {
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addPassages(
                RUN, 3, List.of(CallGraphWriter.node(GO_C), CallGraphWriter.node(GO_B), CallGraphWriter.node(GO_C)));

        final NavigableMap<String, String> first = writer.render(KEY);

        // Names: RUN 0, GO_B 1, GO_C 2.
        assertThat(first.get("b.txt")).isEqualTo("0\t3~0\n");
        assertThat(first.get(CallGraphWriter.PASSAGES)).isEqualTo("1,2\n");
        assertThat(first.get("summary.txt")).contains("passage-edges 2\n");
        assertThat(writer.render(KEY)).as("rendering changes no state").isEqualTo(first);
    }

    @Test
    void theWrittenFilesEqualTheRenderedFiles() throws IOException {
        final Path directory = this.root.resolve("26.3");
        shared().write(directory, KEY);

        final Map<String, String> expected = shared().render(KEY);
        try (var listed = Files.list(directory)) {
            assertThat(listed.map(path -> path.getFileName().toString()))
                    .containsExactlyInAnyOrderElementsOf(expected.keySet());
        }
        for (final Map.Entry<String, String> file : expected.entrySet()) {
            assertThat(Files.readString(directory.resolve(file.getKey()), StandardCharsets.UTF_8))
                    .as(file.getKey())
                    .isEqualTo(file.getValue());
        }
    }

    @Test
    void manySitesInSeveralContextsAddedOutOfOrderRenderByContextThenBytecodeIndex() {
        final List<String> contexts = List.of("[z]", "[a]", "[m]");
        final int siteCount = 100;
        final CallGraphWriter writer = new CallGraphWriter(true);
        for (int index = 0; index < siteCount; index++) {
            final int bci = index * 37 % siteCount;
            for (final String context : contexts) {
                writer.addEdge(RUN, context, bci, EACH, "[]");
            }
        }

        final NavigableMap<String, String> files = writer.render(KEY);

        // Names: EACH 0, RUN 1; contexts: [] 0, [a] 1, [m] 2, [z] 3.
        final StringJoiner column = new StringJoiner(";");
        for (int bci = 0; bci < siteCount; bci++) {
            column.add(bci + ":0@0");
        }
        assertThat(files.get("b.txt")).isEqualTo("1@1\t" + column + "\n1@2\t" + column + "\n1@3\t" + column + "\n");
        assertThat(files.get("summary.txt")).contains("callers 3\n", "sites 300\n", "edges 300\n");
    }

    @Test
    void twoKeysThatDifferOnlyInUnpairedSurrogatesAreRefused() {
        final CallGraphWriter writer = withUnpairedSurrogateKeys();

        assertThatThrownBy(() -> writer.render(KEY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same UTF-8 bytes");
    }

    /** A graph with two reached methods whose keys differ only in an unpaired high surrogate each. */
    private static CallGraphWriter withUnpairedSurrogateKeys() {
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addReached("p/A#a" + Character.MIN_HIGH_SURROGATE + "()V");
        writer.addReached("p/A#a" + (char) (Character.MIN_HIGH_SURROGATE + 1) + "()V");
        return writer;
    }

    @Test
    void aFailedWriteDeletesTheStagedDirectoryAndKeepsTheOldOne() throws IOException {
        final Path directory = this.root.resolve("26.3");
        shared().write(directory, KEY);
        final Map<String, String> old = shared().render(KEY);
        final CallGraphWriter writer = withUnpairedSurrogateKeys();

        assertThatThrownBy(() -> writer.write(directory, KEY)).isInstanceOf(IllegalArgumentException.class);

        assertThat(this.root.resolve("26.3.writing")).doesNotExist();
        assertThat(Files.readString(directory.resolve("b.txt"), StandardCharsets.UTF_8))
                .isEqualTo(old.get("b.txt"));
    }
}
