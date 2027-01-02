package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallGraphWriterTest {

    private static final String RUN = "p/A#run()V";
    private static final String GO_B = "p/B#go()V";
    private static final String GO_C = "p/C#go()V";
    private static final String HASH = "java/lang/Object#hashCode()I";
    private static final List<String> KEY = List.of("client 00", "format x");

    @TempDir
    Path root;

    /** The tiny graph: two sites of A (one with two targets), one site of B into the JDK, unresolved rows. */
    private static CallGraphWriter tiny(final boolean reversed) {
        final CallGraphWriter writer = new CallGraphWriter();
        if (reversed) {
            writer.addPhantom("q/Missing");
            writer.addUnresolved(CallGraphWriter.Unresolved.INDY, RUN, 9, "j/Concat#make");
            writer.addEdge(GO_B, 0, HASH);
            writer.addEdge(RUN, 1, GO_B);
            writer.addEdge(RUN, 4, GO_C);
            writer.addEdge(RUN, 4, GO_B);
        } else {
            writer.addEdge(RUN, 4, GO_B);
            writer.addEdge(RUN, 4, GO_C);
            writer.addEdge(RUN, 4, GO_C);
            writer.addEdge(RUN, 1, GO_B);
            writer.addEdge(GO_B, 0, HASH);
            writer.addUnresolved(CallGraphWriter.Unresolved.INDY, RUN, 9, "j/Concat#make");
            writer.addUnresolved(CallGraphWriter.Unresolved.INDY, RUN, 9, "j/Concat#make");
            writer.addPhantom("q/Missing");
        }
        writer.setReachedMethods(7);
        return writer;
    }

    @Test
    void writesFormatT() {
        final NavigableMap<String, String> files = tiny(false).render(KEY);

        assertThat(files.keySet())
                .containsExactlyInAnyOrder(
                        "names.txt",
                        "0.txt",
                        "1.txt",
                        "2.txt",
                        "3.txt",
                        "4.txt",
                        "5.txt",
                        "6.txt",
                        "7.txt",
                        "8.txt",
                        "9.txt",
                        "a.txt",
                        "b.txt",
                        "c.txt",
                        "d.txt",
                        "e.txt",
                        "f.txt",
                        "passages.txt",
                        "unresolved.txt",
                        "summary.txt",
                        "key.txt");
        assertThat(files.get("names.txt")).isEqualTo(HASH + "\n" + RUN + "\n" + GO_B + "\n" + GO_C + "\n");
        // SHA-1 of "p/A" starts with b, of "p/B" with 7.
        assertThat(files.get("b.txt")).isEqualTo("1\t1:2;4:2,3\n");
        assertThat(files.get("7.txt")).isEqualTo("2\t0:0\n");
        assertThat(files.get("passages.txt")).as("no site has passages").isEmpty();
        files.forEach((name, text) -> {
            if (name.length() == 5 && !name.equals("b.txt") && !name.equals("7.txt")) {
                assertThat(text).as(name).isEmpty();
            }
        });
        assertThat(files.get("unresolved.txt"))
                .isEqualTo("-\t-\tphantom\tq/Missing\n" + RUN + "\t9\tindy\tj/Concat#make\n");
        assertThat(files.get("summary.txt")).isEqualTo("""
                        format 6
                        reached-methods 7
                        callers 2
                        sites 3
                        edges 4
                        passage-edges 0
                        passage-sets 0
                        unresolved indy 1
                        unresolved dispatch 0
                        unresolved empty 0
                        unresolved native 0
                        unresolved phantom 1
                        unresolved passage 0
                        unresolved varhandle 0
                        unresolved upcall 0
                        unresolved reflect 0
                        indy-bootstrap j/Concat#make 1
                        """);
        assertThat(files.get("key.txt")).isEqualTo("client 00\nformat x\n");
    }

    @Test
    void writesTheMainReachedMethodsAsRangesOfIdsAndPassageMarksAsUnresolvedRows() {
        final CallGraphWriter writer = new CallGraphWriter();
        for (final String method : List.of("p/F#f()V", "p/A#a()V", "p/E#e()V", "p/B#b()V", "p/D#d()V", "p/C#c()V")) {
            writer.addReached(method);
        }
        writer.setMainReached(List.of("p/F#f()V", "p/A#a()V", "p/D#d()V", "p/B#b()V", "p/A#a()V"));
        writer.addUnresolved(CallGraphWriter.Unresolved.PASSAGE, "p/A#a()V", 3, "java/util/List#forEach");

        final NavigableMap<String, String> files = writer.render(KEY);

        assertThat(files.get("mainreach.txt")).as("ids 0, 1, 3 and 5 of a to f").isEqualTo("0-1\n3-3\n5-5\n");
        assertThat(files.get("unresolved.txt")).isEqualTo("p/A#a()V\t3\tpassage\tjava/util/List#forEach\n");
        assertThat(files.get("summary.txt"))
                .contains("\nunresolved passage 1\n")
                .endsWith("\nmain-reached 4\n");
        assertThat(new CallGraphWriter().render(KEY))
                .as("without main-reached methods set, the file is not written")
                .doesNotContainKey("mainreach.txt");
    }

    @Test
    void refusesAMainReachedMethodThatIsNotNamed() {
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addReached("p/A#a()V");
        writer.setMainReached(List.of("p/A#a()V", "p/Z#z()V"));

        assertThatThrownBy(() -> writer.render(KEY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("p/Z#z()V");
    }

    @Test
    void writesPassagesAfterTheDirectTargetsOfTheirSite() {
        final String lambda = "p/A#lambda$run$0()V";
        final String each = "java/util/List#forEach(Ljava/util/function/Consumer;)V";
        final List<CallGraphWriter.Node> shared = List.of(CallGraphWriter.node(GO_C), CallGraphWriter.node(lambda));
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addEdge(RUN, 4, each);
        writer.addPassages(RUN, 4, shared);
        writer.addPassages(RUN, 4, List.of(CallGraphWriter.node(GO_B), CallGraphWriter.node(GO_C)));
        writer.addPassages(RUN, 2, shared);
        writer.addPassages(GO_B, 0, List.of());

        final NavigableMap<String, String> files = writer.render(KEY);

        assertThat(files.get("names.txt"))
                .as("a passage target is named")
                .isEqualTo(each + "\n" + lambda + "\n" + RUN + "\n" + GO_B + "\n" + GO_C + "\n");
        assertThat(files.get("b.txt"))
                .as("a passage-only site, then a site's direct targets and its merged passages")
                .isEqualTo("2\t2~0;4:0;4~1\n");
        assertThat(files.get("passages.txt"))
                .as("the passage sets in the order the rows name them, the merged set as one")
                .isEqualTo("1,4\n1,3,4\n");
        assertThat(files.get("7.txt")).as("an empty passage list adds no site").isEmpty();
        assertThat(files.get("summary.txt"))
                .contains("callers 1\n", "sites 2\n", "edges 1\n", "passage-edges 5\n", "passage-sets 2\n");
    }

    @Test
    void refusesPassagesOfTheOtherKind() {
        final CallGraphWriter insensitive = new CallGraphWriter();
        final CallGraphWriter sensitive = new CallGraphWriter(true);
        final List<CallGraphWriter.Node> plain = List.of(CallGraphWriter.node(GO_B));
        final List<CallGraphWriter.Node> qualified = List.of(CallGraphWriter.node(GO_B, "[]"));

        assertThatThrownBy(() -> insensitive.addPassages(RUN, "[]", 1, plain))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> sensitive.addPassages(RUN, 1, qualified)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> insensitive.addPassages(RUN, 1, qualified))
                .hasMessageContaining("a passage with a context");
        assertThatThrownBy(() -> sensitive.addPassages(RUN, "[]", 1, plain))
                .hasMessageContaining("a passage without its context");
        assertThatThrownBy(() -> insensitive.addPassages(RUN, -1, plain)).hasMessageContaining("negative");
        assertThatThrownBy(() -> CallGraphWriter.node("p/A")).hasMessageContaining("not a method key");
    }

    @Test
    void namesAReachedLeafWithoutARow() {
        final String leaf = "p/D#get()I";
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addEdge(RUN, 1, GO_B);
        writer.addReached(RUN);
        writer.addReached(leaf);
        writer.addReached(leaf);

        final NavigableMap<String, String> files = writer.render(KEY);

        assertThat(files.get("names.txt")).isEqualTo(RUN + "\n" + GO_B + "\n" + leaf + "\n");
        // Only the caller with a site has a row: the leaf and the callee are named without one.
        final String rows = files.entrySet().stream()
                .filter(file -> file.getKey().length() == 5)
                .map(Map.Entry::getValue)
                .reduce("", String::concat);
        assertThat(rows).isEqualTo("0\t1:1\n");
        assertThatThrownBy(() -> writer.addReached("p/D.get")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void isDeterministicAcrossInsertionOrder() {
        assertThat(tiny(true).render(KEY)).isEqualTo(tiny(false).render(KEY));
    }

    @Test
    void sortsNamesByUtf8BytesNotByUtf16Units() {
        final String replacement = "p/A#�()V";
        final String supplementary = "p/A#😀()V";
        final CallGraphWriter writer = new CallGraphWriter();
        writer.addEdge(supplementary, 0, replacement);

        // UTF-16 order puts the surrogate pair first; UTF-8 byte order (EF BF BD before F0 9F 98 80) does not.
        assertThat(supplementary.compareTo(replacement)).isNegative();
        assertThat(writer.render(KEY).get("names.txt")).isEqualTo(replacement + "\n" + supplementary + "\n");
    }

    @Test
    void rejectsMalformedInput() {
        final CallGraphWriter writer = new CallGraphWriter();

        assertThatThrownBy(() -> writer.addEdge(RUN, -1, GO_B)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.addEdge("p/A.run", 0, GO_B)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.addEdge(RUN, 0, "p/B#go\t()V")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.addUnresolved(CallGraphWriter.Unresolved.PHANTOM, RUN, 0, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.render(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void writeReplacesTheDirectoryAndLeavesNoSibling() throws IOException {
        final Path directory = this.root.resolve("26.3");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("stale.txt"), "old", StandardCharsets.UTF_8);

        tiny(false).write(directory, KEY);

        final Map<String, String> expected = tiny(false).render(KEY);
        try (Stream<Path> files = Files.list(directory)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .containsExactlyInAnyOrderElementsOf(expected.keySet());
        }
        for (final Map.Entry<String, String> file : expected.entrySet()) {
            final byte[] bytes = Files.readAllBytes(directory.resolve(file.getKey()));
            assertThat(bytes).isEqualTo(file.getValue().getBytes(StandardCharsets.UTF_8));
            assertThat(new String(bytes, StandardCharsets.UTF_8))
                    .doesNotContain("\r")
                    .doesNotStartWith("﻿");
        }
        try (Stream<Path> siblings = Files.list(this.root)) {
            assertThat(siblings.map(file -> file.getFileName().toString())).containsExactly("26.3");
        }
    }
}
