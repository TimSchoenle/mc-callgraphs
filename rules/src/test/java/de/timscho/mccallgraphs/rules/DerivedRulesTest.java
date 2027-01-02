package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DerivedRulesTest {
    @TempDir
    private Path folder;

    private List<RuleAnswer> ask(final PlantedResult planted) throws IOException {
        planted.write();
        return DerivedRules.ask(this.folder.resolve("raw"), PlantedResult.files(this.folder, GsonWorld.classes()));
    }

    @Test
    void theFileHasTheRunTheNameOfTheRulesAndEveryRule() throws IOException {
        final List<RuleAnswer> answers = this.ask(GsonWorld.plant(this.folder.resolve("raw"), false));
        final Path target = this.folder.resolve(DerivedRules.FILE);

        DerivedRules.write(this.folder.resolve("raw"), answers, target);

        final List<String> rows;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(target)), StandardCharsets.ISO_8859_1))) {
            rows = in.lines().toList();
        }
        assertThat(rows).startsWith("# raw 3 derived " + PlantedResult.RUN, "rules\t" + DerivedRules.KEY);
        assertThat(rows.getLast()).isEqualTo("# end " + (rows.size() - 2));
        assertThat(rows.stream().filter(row -> row.startsWith("rule\t")))
                .containsExactly(
                        "rule\tdeclared-exceptions\t0\t10",
                        "rule\tjvm-exceptions\t0\t0",
                        "rule\tjoinings\t0\t0",
                        "rule\tgson-write\t0\t6",
                        "rule\tnative-handles\t0\t0");
        assertThat(rows).containsSubsequence(answers.get(3).rows());
        assertThatThrownBy(() -> DerivedRules.write(this.folder.resolve("raw"), answers, target))
                .isInstanceOf(IOException.class);
    }

    @Test
    void aRuleThatStandsDownLeavesNoFileAndIsNamedWithoutItsReason() throws IOException {
        final PlantedResult planted = GsonWorld.plant(this.folder.resolve("raw"), false)
                .change(
                        "N 0@0 1 1 de.timscho.mccallgraphs.rules.sample.Values",
                        "I 0@0 1 1 -1 [] a.Main#any ()Ljava/lang/Object; static");
        final List<RuleAnswer> answers = this.ask(planted);
        final Path target = this.folder.resolve(DerivedRules.FILE);

        assertThatThrownBy(() -> DerivedRules.write(this.folder.resolve("raw"), answers, target))
                .isInstanceOf(IOException.class)
                .hasMessage("the rule gson-write stands down");
        assertThat(target).doesNotExist();

        DerivedRules.writeNotes(answers, this.folder.resolve("notes.txt"));
        assertThat(this.folder.resolve("notes.txt"))
                .content()
                .contains("== gson-write 4 1", "a value of the type Object");
    }

    /** Any change of the rules, also of a helper they share, has to be looked at: does a row of a result change? */
    @Test
    void theNameOfTheRulesBelongsToTheirSources() throws IOException, URISyntaxException, NoSuchAlgorithmException {
        final Path sources = PlantedResult.sources();
        final MessageDigest digest = MessageDigest.getInstance("SHA-256");
        final List<Path> files;
        try (Stream<Path> all = Files.walk(sources)) {
            files = all.filter(Files::isRegularFile)
                    .sorted((one, other) -> name(sources, one).compareTo(name(sources, other)))
                    .toList();
        }
        assertThat(files).hasSizeGreaterThan(30);
        for (final Path file : files) {
            digest.update((name(sources, file) + "\n").getBytes(StandardCharsets.UTF_8));
            digest.update(Files.readString(file).replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8));
        }
        final String known;
        try (var in = Objects.requireNonNull(DerivedRulesTest.class.getResourceAsStream("rules.sha256"))) {
            known = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }

        assertThat(HexFormat.of().formatHex(digest.digest()))
                .as("The rules changed. If a row of any result can change, give DerivedRules.KEY a new value first."
                        + " Then write the new checksum into rules.sha256.")
                .isEqualTo(known);
    }

    private static String name(final Path sources, final Path file) {
        return sources.relativize(file).toString().replace('\\', '/');
    }
}
