package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The context growth plugin on a fixture whose one scoped class receives twelve allocation sites: under one-object
 * hybrid contexts {@code Cell#touch} (its field store keeps it from being an effect-free leaf, which
 * {@link EffectFreeLeaves} gives the empty context) is analysed once per receiver object, so it gains twelve contexts,
 * each keyed by
 * one allocation site of {@code main}, and every one of them is created by a call edge out of {@code main}. The run
 * with the plugin writes the same call graph as the run without it.
 */
@SlowTest
class ContextGrowthPluginTest {

    private static final int SITES = 12;
    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    private static final String TOUCH = "fixture/Main$Cell#touch()V";
    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String PLUGINS = "cs:1-scopeHybrid;implicit-entries:false;only-app:true;"
            + "handle-invokedynamic:false;plugins:[" + CallGraphEntries.class.getName() + ",";

    @TempDir
    Path root;

    @Test
    void countsTheContextsEachAllocationSiteGivesAScopedMethodAndChangesNoResult() throws IOException {
        final Path jar = this.fixtureJar();

        final Path plain = this.analyse(jar, "plain", CallGraphDump.class.getName() + "]");
        final Path measured;
        System.setProperty(ContextGrowthPlugin.THRESHOLD, "1");
        try {
            measured = this.analyse(
                    jar, "measured", ContextGrowthPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]");
        } finally {
            System.clearProperty(ContextGrowthPlugin.THRESHOLD);
        }

        final List<Path> plainFiles = files(plain);
        assertThat(files(measured))
                .as("the plugin writes nothing into the graph's directory")
                .isEqualTo(plainFiles);
        for (final Path file : plainFiles) {
            assertThat(Files.readAllBytes(measured.resolve(file)))
                    .as(file.toString())
                    .isEqualTo(Files.readAllBytes(plain.resolve(file)));
        }
        assertThat(Files.exists(this.root.resolve("plain" + ContextGrowthPlugin.DIRECTORY_SUFFIX)))
                .isFalse();

        final Path directory = this.root.resolve("measured" + ContextGrowthPlugin.DIRECTORY_SUFFIX);
        final List<String> cumulative =
                Files.readAllLines(directory.resolve(ContextGrowthPlugin.FINAL), StandardCharsets.UTF_8);
        assertThat(cumulative)
                .as("the scoped method under each of its receiver objects")
                .contains("method\t" + SITES + "\t" + TOUCH, "class\t" + (2 * SITES) + "\tfixture.Main$Cell")
                .as("its constructor and itself are created by call edges out of main")
                .contains("caller\t" + (2 * SITES) + "\t" + MAIN)
                .contains("kind\t" + SITES + "\tVIRTUAL", "kind\t" + SITES + "\tSPECIAL");
        assertThat(cumulative.stream()
                        .filter(row -> row.startsWith("element\t2\tnew fixture.Main$Cell at " + MAIN + "[")))
                .as("each allocation site keys the constructor's and touch's context")
                .hasSize(SITES);

        final String blocks = Files.readString(directory.resolve(ContextGrowthPlugin.BLOCKS), StandardCharsets.UTF_8);
        assertThat(blocks)
                .as("the finish logs the last interval's block")
                .startsWith("ctxg at ")
                .contains("+" + (2 * SITES + 1) + " CS methods", "empty context +1 (total 1)")
                .contains("by a new call edge +" + (2 * SITES) + " (total " + (2 * SITES) + ")")
                .contains("  top method rows (new, total):\n    +" + SITES + "\t" + SITES
                        + "\tfixture/Main$Cell#<init>()V\n" + "    +" + SITES + "\t" + SITES + "\t" + TOUCH + "\n")
                .contains("  top caller rows (new, total):\n    +" + (2 * SITES) + "\t" + (2 * SITES) + "\t" + MAIN);
        try (Stream<Path> listed = Files.list(directory)) {
            assertThat(listed.map(path -> path.getFileName().toString()))
                    .as("the interval over the threshold writes its rows")
                    .anyMatch(name -> name.matches("ctxg-\\d{6}-\\d+\\.tsv"));
        }
    }

    private static List<Path> files(final Path directory) throws IOException {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile)
                    .map(directory::relativize)
                    .sorted()
                    .toList();
        }
    }

    private Path analyse(final Path jar, final String name, final String plugins) throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of("fixture/"),
                PLUGINS + plugins,
                KEY);
        return out;
    }

    private Path fixtureJar() throws IOException {
        final StringBuilder calls = new StringBuilder();
        for (int site = 0; site < SITES; site++) {
            calls.append("        new Cell().touch();\n");
        }
        final String source = "package fixture;\n\npublic final class Main {\n"
                + "    static final class Cell {\n        boolean touched;\n\n"
                + "        void touch() { touched = true; }\n    }\n\n"
                + "    public static void main(String[] args) {\n" + calls + "    }\n}\n";
        final Path sources = Files.createDirectories(this.root.resolve("src"));
        final Path main = Files.writeString(sources.resolve("Main.java"), source, StandardCharsets.UTF_8);
        final Path classes = Files.createDirectories(this.root.resolve("classes"));
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), main.toString()))
                .isZero();
        final Path jar = this.root.resolve("cells.jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }
}
