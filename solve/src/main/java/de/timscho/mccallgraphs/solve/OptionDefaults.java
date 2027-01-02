package de.timscho.mccallgraphs.solve;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.config.AnalysisConfig;
import pascal.taie.config.AnalysisOptions;
import pascal.taie.config.ConfigException;
import pascal.taie.config.Configs;

/**
 * The options of the key without those at their default value: an option of the pointer analysis whose value, read as
 * Tai-e reads it, equals the default its option definitions give ({@code tai-e-analyses.yml} of the Tai-e jar, the
 * file the analysis merges the options into) is left out, as the analysis runs the same with it and without it. The
 * definitions are in the Tai-e jar, whose digest is a key line ({@code taie}), so a changed default changes the key.
 * Every other option stays: one the definitions do not name (the run's own options, which the run takes out before the
 * analysis sees the options, {@link CallGraphRun#taieOptions}), one set away from its default, and one whose value Tai-e
 * cannot read as it stands in the key (a placeholder, {@link ProfilePaths}).
 */
final class OptionDefaults {

    /** The id of an analysis definition that holds one option, to read a value as Tai-e reads it. */
    private static final String PROBE_ID = "option-value";

    private OptionDefaults() {}

    /**
     * The pointer analysis's option definitions, from the Tai-e jar on the class path.
     *
     * @return the options with their default values
     * @throws IOException if the definitions cannot be read
     * @throws IllegalStateException if they define no pointer analysis
     */
    static AnalysisOptions pointerAnalysis() throws IOException {
        try (InputStream in = Objects.requireNonNull(Configs.getAnalysisConfig(), "Tai-e's analysis definitions")) {
            return AnalysisConfig.parseConfigs(in).stream()
                    .filter(config -> PointerAnalysis.ID.equals(config.getId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Tai-e defines no analysis " + PointerAnalysis.ID))
                    .getOptions();
        }
    }

    /**
     * Canonical options without the options at their default value.
     *
     * @param canonical the canonical options ({@link CallGraphKey#canonicalOptions})
     * @param defaults the definitions ({@link #pointerAnalysis})
     * @return the canonical options without them, in their order
     */
    static String withoutDefaults(final String canonical, final AnalysisOptions defaults) {
        final List<String> kept = new ArrayList<>();
        for (final String pair : canonical.split(";", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            final int colon = pair.indexOf(':');
            final String name = pair.substring(0, colon);
            if (!defaults.has(name) || !atDefault(name, pair.substring(colon + 1), defaults.get(name))) {
                kept.add(pair);
            }
        }
        return String.join(";", kept);
    }

    /** Whether a value, read as Tai-e reads the options' text (YAML, {@code name: value}), equals the default. */
    private static boolean atDefault(final String name, final String value, final Object defaultValue) {
        final String definition = "- id: " + PROBE_ID + "\n  options:\n    " + name + ": " + value + "\n";
        final List<AnalysisConfig> read;
        try {
            read = AnalysisConfig.parseConfigs(new ByteArrayInputStream(definition.getBytes(StandardCharsets.UTF_8)));
        } catch (final ConfigException e) {
            // A value Tai-e cannot read as it stands in the key (a placeholder the run replaces) is no default.
            return false;
        }
        final AnalysisOptions options = read.get(0).getOptions();
        return options.has(name) && Objects.equals(options.get(name), defaultValue);
    }
}
