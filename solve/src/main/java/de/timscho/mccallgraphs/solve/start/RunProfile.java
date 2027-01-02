package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/** The settings of one run: the common ones and the changes made to them. */
final class RunProfile {

    private static final String PLUGINS = "plugins";

    private final Map<String, String> options = new LinkedHashMap<>();
    private final List<String> entries = new ArrayList<>();
    private final Set<String> empty = new LinkedHashSet<>();
    private String main;

    private RunProfile(final String main) {
        this.main = main;
    }

    /**
     * Reads the common settings.
     *
     * @throws RefusedException if the file has a key that no run knows, or an option twice
     */
    static RunProfile read(final Path file) throws IOException, RefusedException {
        final Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        if (!properties.stringPropertyNames().equals(Set.of("main", "entries", "options"))) {
            throw new RefusedException(
                    Fault.Kind.SETTING,
                    "the common settings have other keys than main, entries and options: "
                            + properties.stringPropertyNames());
        }
        final RunProfile profile = new RunProfile(
                Objects.requireNonNull(properties.getProperty("main")).strip());
        properties
                .getProperty("entries", "")
                .lines()
                .flatMap(line -> List.of(line.split("\\s+")).stream())
                .filter(entry -> !entry.isEmpty())
                .forEach(profile.entries::add);
        for (final String pair : properties.getProperty("options", "").split(";", -1)) {
            final int colon = pair.indexOf(':');
            if (colon < 1) {
                throw new RefusedException(Fault.Kind.SETTING, "no option with a value: " + pair);
            }
            if (profile.options.put(
                            pair.substring(0, colon).strip(),
                            pair.substring(colon + 1).strip())
                    != null) {
                throw new RefusedException(Fault.Kind.SETTING, "an option twice: " + pair);
            }
        }
        return profile;
    }

    /**
     * Makes one change.
     *
     * @throws RefusedException if it changes nothing, as then it is not what its writer believed
     */
    void apply(final Setting setting) throws RefusedException {
        final boolean changed = switch (setting.action()) {
            case MAIN -> this.setMain(setting.value());
            case SET -> !setting.value().equals(this.options.put(setting.key(), setting.value()));
            case DROP_OPTION -> this.options.remove(setting.key()) != null;
            case DROP_PLUGIN -> this.drop(setting.key());
            case EMPTY -> this.empty.add(setting.key());
            case ENTRY -> !this.entries.contains(setting.key()) && this.entries.add(setting.key());
        };
        if (!changed) {
            throw new RefusedException(Fault.Kind.SETTING, "a setting that changes nothing: " + setting);
        }
    }

    private boolean setMain(final String name) {
        final boolean changed = !this.main.equals(name);
        this.main = name;
        return changed;
    }

    private boolean drop(final String plugin) {
        final List<String> named = new ArrayList<>(this.plugins());
        final boolean changed = named.remove(plugin);
        this.options.put(PLUGINS, "[" + String.join(",", named) + "]");
        return changed;
    }

    /** The plug-ins in the order they run. */
    List<String> plugins() {
        final String value = this.options.getOrDefault(PLUGINS, "[]");
        return List.of(value.substring(1, value.length() - 1).split(",", -1));
    }

    /** The options in their order. */
    Map<String, String> options() {
        return Collections.unmodifiableMap(this.options);
    }

    /** Sets an option the start works out itself. */
    void set(final String option, final String value) {
        this.options.put(option, value);
    }

    /** Whether a file with a method of the game is to be empty. */
    boolean isEmpty(final String file) {
        return this.empty.contains(file);
    }

    /** The settings as the run reads them. */
    String text() {
        return "main=" + this.main + "\nentries=" + String.join(" ", this.entries) + "\noptions="
                + this.options.entrySet().stream()
                        .map(option -> option.getKey() + ":" + option.getValue())
                        .collect(Collectors.joining(";"))
                + "\n";
    }
}
