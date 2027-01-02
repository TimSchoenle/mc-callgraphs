package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class ProfilePathsTest {

    private static final String C = "C:";
    private static final String D = "D:";
    private static final String E = "E:";
    private static final String W = "W:";

    private static final List<ProfilePaths.Jar> LIBRARIES = List.of(
            new ProfilePaths.Jar("com.mojang:brigadier:1.3.10/brigadier-1.3.10.jar", C + "/cache/brigadier-1.3.10.jar"),
            new ProfilePaths.Jar("com.mojang:authlib:9.0.75/authlib-9.0.75.jar", C + "/cache/authlib-9.0.75.jar"),
            new ProfilePaths.Jar("com.mojang:authlibx:1.0/authlibx-1.0.jar", C + "/cache/authlibx-1.0.jar"));

    @Test
    void placeholdersResolveToTheJarsTheAnalysisReads() {
        assertThat(ProfilePaths.resolve(
                        "a:1;gson-entry-jars:{client}|{lib:com.mojang:authlib};reflection-client-jars:{client};b:2",
                        W + "/work/client-side-folded.jar",
                        LIBRARIES,
                        null))
                .isEqualTo(
                        "a:1;gson-entry-jars:" + W + "/work/client-side-folded.jar|" + C + "/cache/authlib-9.0.75.jar;"
                                + "reflection-client-jars:" + W + "/work/client-side-folded.jar;b:2");
    }

    @Test
    void optionsWithoutPlaceholdersStayAsTheyAre() {
        final String options = "cs:1-scopeHybrid;plugins:[a.B,c.D];context-classes:[java/lang/invoke/]";
        assertThat(ProfilePaths.resolve(options, "client.jar", LIBRARIES, null)).isEqualTo(options);
    }

    @Test
    void anUnknownOrAmbiguousPlaceholderIsRefused() {
        assertThatThrownBy(() -> ProfilePaths.resolve("a:{server}", "c.jar", LIBRARIES, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("{server}");
        assertThatThrownBy(() -> ProfilePaths.resolve("a:{lib:com.mojang:datafixerupper}", "c.jar", LIBRARIES, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names 0 analysed libraries");
        assertThatThrownBy(() -> ProfilePaths.resolve("a:{lib:com.mojang}", "c.jar", LIBRARIES, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("group:name");
        final List<ProfilePaths.Jar> twice = List.of(
                new ProfilePaths.Jar("g:n:1/n-1.jar", "a.jar"), new ProfilePaths.Jar("g:n:1/n-1-extra.jar", "b.jar"));
        assertThatThrownBy(() -> ProfilePaths.resolve("a:{lib:g:n}", "c.jar", twice, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names 2 analysed libraries");
    }

    @Test
    void onlyAbsolutePathsAreRefused() {
        assertThatCode(() -> ProfilePaths.requireNoPath(
                        "a:{client}|{lib:g:n};context-classes:[java/lang/invoke/,jdk/internal/reflect/];plugins:[a.B]"))
                .doesNotThrowAnyException();
        for (final String options :
                List.of("a:" + D + "/x.jar", "a:x|\\\\host\\share\\x.jar", "a:[/opt/x.jar]", "a:{client},/x")) {
            assertThatThrownBy(() -> ProfilePaths.requireNoPath(options))
                    .as(options)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theCheckedInProfileNamesNoPathAndResolvesItsJars() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final String options = profile.getProperty("options");
        assertThatCode(() -> ProfilePaths.requireNoPath(options)).doesNotThrowAnyException();
        assertThat(CallGraphKey.canonicalOptions(
                        ProfilePaths.resolve(options, W + "/folded.jar", LIBRARIES, W + "/tree/callgraph/libraries")))
                .contains("gson-entry-jars:" + W + "/folded.jar|" + C + "/cache/authlib-9.0.75.jar")
                .contains("reflection-client-jars:" + W + "/folded.jar")
                .contains("library-data:" + W + "/tree/callgraph/libraries")
                .doesNotContain("{");
    }

    @Test
    void aJarNamedOtherThanByAPlaceholderIsRefused() {
        for (final String options : List.of("a:file:/" + C + "/x.jar", "a:build/x.jar", "a:{client}|..\\x.jar")) {
            assertThatThrownBy(() -> ProfilePaths.requireNoPath(options))
                    .as(options)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /** The library data directory is named by its placeholder in the profile and the key, by its path in the run. */
    @Test
    void theLibraryDataPlaceholderResolvesToTheRunsDirectoryAndNeedsOne() {
        final String options = "a:1;library-data:{libraries}";

        assertThatCode(() -> ProfilePaths.requireNoPath(options)).doesNotThrowAnyException();
        assertThat(ProfilePaths.resolve(options, "c.jar", LIBRARIES, E + "/tree/callgraph/libraries"))
                .isEqualTo("a:1;library-data:" + E + "/tree/callgraph/libraries");
        assertThatThrownBy(() -> ProfilePaths.resolve(options, "c.jar", LIBRARIES, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("{libraries}")
                .hasMessageContaining(CallGraphRun.LIBRARY_DATA);
        assertThatThrownBy(() -> ProfilePaths.resolve(options, "c.jar", LIBRARIES, C + "/a;b/libraries"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("separator");
    }

    @Test
    void aResolvedJarWithAnOptionSeparatorIsRefused() {
        assertThatThrownBy(() -> ProfilePaths.resolve("a:{client}", C + "/a;b/client.jar", LIBRARIES, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("separator");
    }

    @Test
    void optionsHandedToTheAnalysisMustHoldNoPlaceholder() {
        assertThatThrownBy(() -> ProfilePaths.requireResolved("a:1;gson-entry-jars:{client}|" + C + "/x.jar"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("{client}");
        assertThatCode(() -> ProfilePaths.requireResolved("a:1;plugins:[a.B];context-classes:[java/lang/invoke/]"))
                .doesNotThrowAnyException();
    }
}
