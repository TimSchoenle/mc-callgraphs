package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** The plugin list of the checked-in call graph profile. */
class ProfilePluginsTest {

    /**
     * The plugins Tai-e adds itself in {@code PointerAnalysis.setPlugin} for this profile (the pointer analysis with
     * the lambda model, no invokedynamic handling, string constant reflection and Java 9 string concatenation).
     */
    private static final List<String> ADDED_BY_TAIE = List.of(
            "pascal.taie.analysis.pta.plugin.AnalysisTimer",
            "pascal.taie.analysis.pta.plugin.EntryPointHandler",
            "pascal.taie.analysis.pta.plugin.ClassInitializer",
            "pascal.taie.analysis.pta.plugin.ThreadHandler",
            "pascal.taie.analysis.pta.plugin.natives.NativeModeller",
            "pascal.taie.analysis.pta.plugin.exception.ExceptionAnalysis",
            "pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis",
            "pascal.taie.analysis.pta.plugin.invokedynamic.Java9StringConcatHandler",
            "pascal.taie.analysis.pta.plugin.reflection.ReflectionAnalysis",
            "pascal.taie.analysis.pta.plugin.ResultProcessor");

    private static List<String> profilePlugins() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final String prefix = "plugins:[";
        final List<String> plugins = new ArrayList<>();
        for (final String pair :
                CallGraphKey.canonicalOptions(profile.getProperty("options")).split(";", -1)) {
            if (pair.startsWith(prefix) && pair.endsWith("]")) {
                for (final String plugin :
                        pair.substring(prefix.length(), pair.length() - 1).split(",", -1)) {
                    plugins.add(plugin.strip());
                }
            }
        }
        return plugins;
    }

    @Test
    void theProfileDoesNotNameAPluginTaieAddsItself() throws IOException {
        final List<String> plugins = profilePlugins();
        assertThat(plugins).as("the profile's plugin list is read").isNotEmpty();
        assertThat(plugins)
                .as("a plugin Tai-e adds itself would run twice and repeat every fact it derives")
                .doesNotContainAnyElementsOf(ADDED_BY_TAIE);
    }
}
