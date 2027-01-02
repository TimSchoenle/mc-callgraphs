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
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.config.AnalysisOptions;

class OptionDefaultsTest {

    @Test
    void anOptionAtItsDefaultIsLeftOutAndOneAwayFromItStays() throws IOException {
        final AnalysisOptions defaults = OptionDefaults.pointerAnalysis();

        assertThat(defaults.get("only-app")).as("the definitions' default").isEqualTo(false);
        assertThat(OptionDefaults.withoutDefaults("a:1;cs:ci;only-app:false;pfg-cycle-collapse-pace:0", defaults))
                .isEqualTo("a:1");
        assertThat(OptionDefaults.withoutDefaults(
                        "a:1;cs:1-scopeHybrid;only-app:true;pfg-cycle-collapse-pace:64", defaults))
                .isEqualTo("a:1;cs:1-scopeHybrid;only-app:true;pfg-cycle-collapse-pace:64");
        assertThat(OptionDefaults.withoutDefaults("gson-entry-jars:null", defaults))
                .as("a null default")
                .isEmpty();
        assertThat(OptionDefaults.withoutDefaults("gson-entry-jars:{client}|{lib:g:lib}", defaults))
                .as("a placeholder Tai-e cannot read stays")
                .isEqualTo("gson-entry-jars:{client}|{lib:g:lib}");
        assertThat(OptionDefaults.withoutDefaults("only-app:'false'", defaults))
                .as("a text is not the boolean default")
                .isEqualTo("only-app:'false'");
    }

    @TempDir
    Path root;

    private List<String> key(final String options) throws IOException {
        final Path file = this.root.resolve("any.jar");
        Files.writeString(file, "any", StandardCharsets.UTF_8);
        Files.createDirectories(this.root.resolve("jdk/lib"));
        Files.writeString(this.root.resolve("jdk/lib/modules"), "modules", StandardCharsets.UTF_8);
        Files.createDirectories(this.root.resolve("plugin"));
        Files.writeString(this.root.resolve("plugin/p.txt"), "p", StandardCharsets.UTF_8);
        return CallGraphKey.compute(new CallGraphKey.Inputs(
                file,
                "fixture",
                List.of(),
                "25",
                this.root.resolve("jdk"),
                List.of(new CallGraphKey.Library("g:a:1", file)),
                this.root.resolve("plugin"),
                null,
                options,
                "p.Main",
                List.of(),
                List.of(),
                List.of()));
    }

    @Test
    void theKeyOfAnOptionAtItsDefaultEqualsTheKeyWithoutIt() throws IOException {
        assertThat(this.key("a:1;only-app:false;implicit-entries:true")).isEqualTo(this.key("a:1"));
        assertThat(this.key("a:1;only-app:true")).contains("options a:1;only-app:true");
    }

    @Test
    void noRunOptionIsATaieOption() throws IOException {
        final AnalysisOptions defaults = OptionDefaults.pointerAnalysis();
        final List<String> own = new ArrayList<>(CallGraphRun.UNSAFE_RULE_OPTIONS);
        own.addAll(List.of(
                CallGraphRun.CONTEXT_CLASSES_OPTION,
                CallGraphRun.LIBRARY_CALLBACKS_OPTION,
                CallGraphRun.INSTANCE_OF_FOLD_OPTION,
                CallGraphRun.INSTANCELESS_TYPES_OPTION,
                LibraryScopePlugin.OPTION));

        assertThat(own)
                .as("the run takes them out before Tai-e reads the options, so Tai-e's defaults do not describe them")
                .noneMatch(defaults::has);
    }

    @Test
    void theProfileLosesOnlyItsOptionsAtTheirDefault() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final String canonical = CallGraphKey.canonicalOptions(profile.getProperty("options"));
        final List<String> all = List.of(canonical.split(";", -1));
        final List<String> kept = List.of(OptionDefaults.withoutDefaults(canonical, OptionDefaults.pointerAnalysis())
                .split(";", -1));

        assertThat(all).containsAll(kept);
        assertThat(all.stream().filter(pair -> !kept.contains(pair)))
                .as("the profile's options at their default")
                .contains("only-app:false", "implicit-entries:true");
    }
}
