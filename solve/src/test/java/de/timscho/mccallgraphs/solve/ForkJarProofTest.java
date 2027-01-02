package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** {@link ForkJarProof} accepts two builds of one commit, and nothing else. */
class ForkJarProofTest {

    private static final String TYPE = "a/Type.class";

    private final ForkJarProof proof = new ForkJarProof();
    private final Map<String, byte[]> old = files(TYPE, "plain", "config.yaml", "a\r\nb\r\n", "table.txt", "row");
    private final Map<String, byte[]> now = files(TYPE, "debug", "config.yaml", "a\nb\n", "table.txt", "row");
    private final Map<String, byte[]> plain = files(TYPE, "plain");
    private final Map<String, byte[]> debug = files(TYPE, "debug");

    @Test
    void twoBuildsOfOneCommitAreAccepted() {
        this.now.put("COPYING", bytes("licence"));

        assertThat(this.proof.compare(this.old, this.now, this.plain, this.debug))
                .isEqualTo(4);
        assertThat(this.proof.faults()).isEmpty();
    }

    @Test
    void aClassThatTheSourcesDoNotGiveIsAFaultInEachJar() {
        this.old.put(TYPE, bytes("other"));
        this.now.remove(TYPE);

        this.proof.compare(this.old, this.now, this.plain, this.debug);

        assertThat(this.proof.faults())
                .containsExactly(
                        "new jar: " + TYPE + " is not what the sources give",
                        "old jar: " + TYPE + " is not what the sources give");
    }

    @Test
    void anotherFileThatDiffersOrIsMissingIsAFault() {
        this.now.put("table.txt", bytes("changed"));
        this.now.put("config.yaml", bytes("a\nc\n"));
        this.now.put("b/Added.class", bytes("added"));

        this.proof.compare(this.old, this.now, this.plain, this.debug);

        assertThat(this.proof.faults()).containsExactly("b/Added.class", "config.yaml", "table.txt");
    }

    @Test
    void withoutCompiledClassesNothingIsProven() {
        this.proof.compare(this.old, this.old, Map.of(), Map.of());

        assertThat(this.proof.faults()).containsExactly("the two folders do not hold the same classes");
    }

    private static Map<String, byte[]> files(final String... namesAndTexts) {
        final Map<String, byte[]> files = new TreeMap<>();
        for (int index = 0; index < namesAndTexts.length; index += 2) {
            files.put(namesAndTexts[index], bytes(namesAndTexts[index + 1]));
        }
        return files;
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
