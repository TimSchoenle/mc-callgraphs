package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The run's option {@code analysed-libraries}: parsed, kept out of Tai-e's options, and the dump's scope. */
class LibraryScopeOptionsTest {

    private static final String DUMP = CallGraphDump.class.getName();
    private static final String SCOPE = LibraryScopePlugin.class.getName();

    @Test
    void optionsWithoutTheScopeAreHandedToTaieUnchanged() {
        final String canonical = CallGraphKey.canonicalOptions("only-app:false;plugins:[" + DUMP + "]");

        assertThat(CallGraphRun.analysedLibraries(canonical)).isEmpty();
        assertThat(CallGraphRun.taieOptions(canonical)).isEqualTo(canonical);
    }

    @Test
    void theScopeLeavesTaiesOptionsAndPutsItsPluginFirst() {
        final String canonical = CallGraphKey.canonicalOptions(
                "only-app:false;analysed-libraries:[java/lang/invoke/, java/io/];plugins:[" + DUMP + "]");

        assertThat(CallGraphRun.analysedLibraries(canonical)).containsExactly("java/lang/invoke/", "java/io/");
        assertThat(CallGraphRun.taieOptions(canonical))
                .isEqualTo("only-app:false;plugins:[" + SCOPE + "," + DUMP + "]");
    }

    @Test
    void theScopeNeedsTheFullScopePairAndNonEmptyPrefixes() {
        assertThatThrownBy(() -> CallGraphRun.analysedLibraries(
                        CallGraphKey.canonicalOptions("only-app:true;analysed-libraries:[java/io/]")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("only-app:false");
        assertThatThrownBy(() -> CallGraphRun.analysedLibraries(
                        CallGraphKey.canonicalOptions("only-app:false;analysed-libraries:[java/io/,]")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty prefix");
        for (final String prefix : List.of("java.lang.invoke.", "java/lang/invoke", "java/a|b/")) {
            assertThatThrownBy(() -> CallGraphRun.analysedLibraries(
                            CallGraphKey.canonicalOptions("only-app:false;analysed-libraries:[" + prefix + "]")))
                    .as(prefix)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ending in /");
        }
        assertThatThrownBy(() -> CallGraphRun.analysedLibraries(
                        CallGraphKey.canonicalOptions("only-app:false;analysed-libraries:java/io/")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("[prefix,...]");
    }

    @Test
    void onlyTheFullScopeIsTheFullScope(@TempDir final Path directory) throws IOException {
        final Path jar = directory.resolve("client.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("META-INF/"));
        }
        final ClientClasses client = ClientClasses.of(jar);

        assertThat(run(jar, client, false, List.of()).fullScope()).isTrue();
        assertThat(run(jar, client, false, List.of("java/io/")).fullScope()).isFalse();
        assertThat(run(jar, client, true, List.of()).fullScope()).isFalse();
        assertThatThrownBy(() -> run(jar, client, true, List.of("java/io/")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("app-only");
    }

    private static SolvedGraphDump.Run run(
            final Path jar, final ClientClasses client, final boolean onlyApp, final List<String> libraries) {
        return new SolvedGraphDump.Run(jar, client, List.of(), List.of(), onlyApp, libraries, false);
    }
}
