package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The jars an analysis option names, written in the profile as placeholders and resolved by the run: {@code {client}}
 * is the client jar the analysis reads (the folded copy under the client-side premise, else the client as its Java
 * reads it) and {@code {lib:group:name}} the analysed jar of the one library of that group and name, whatever its
 * version; {@code {libraries}} is the directory of the library data (the Tai-e fork's option {@code library-data},
 * {@value CallGraphRun#LIBRARY_DATA}). The profile and the key hold the placeholders, so neither names a path: what they
 * stand for is in the key already (the {@code client} and {@code lib} lines, the fold's sources, the client-side getter,
 * the {@code data} lines of the directories the analysis opens, {@link HandReadTables#libraryDataLines}), and the same
 * inputs give the same key in any tree and on any host. Only the options handed to the analysis hold the paths.
 *
 * <p>The analysis compares the jars of such an option with the origin of each class it reads, so a placeholder
 * resolves to exactly the path the analysis reads that jar from.
 */
final class ProfilePaths {

    /** The placeholder of the client jar the analysis reads. */
    static final String CLIENT = "{client}";

    /** The start of the placeholder of a library jar, followed by {@code group:name} and a closing brace. */
    static final String LIBRARY = "{lib:";

    /** The placeholder of the directory of the library data. */
    static final String LIBRARY_DATA = "{libraries}";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[^{}]*}");

    /** An absolute path: a leading separator, or a drive letter and a separator. */
    private static final Pattern ABSOLUTE = Pattern.compile("(?:[A-Za-z]:)?[\\\\/].*");

    /** What separates the jars or names inside an option's value. */
    private static final Pattern VALUE_PARTS = Pattern.compile("[|,\\[\\]]");

    /** The characters the analysis splits an option string at, which a resolved jar path must not hold. */
    private static final Pattern SEPARATORS = Pattern.compile("[;|,\\[\\]]");

    private ProfilePaths() {}

    /**
     * An analysed library jar.
     *
     * @param coordinate the library's coordinate as the key names it, {@code group:name:version/file}
     * @param jar the path the analysis reads the jar from
     */
    record Jar(String coordinate, String jar) {}

    /**
     * Replaces every placeholder of options by the path it stands for.
     *
     * @param options the options, {@code name:value} separated by {@code ;}
     * @param client the path the analysis reads the client from
     * @param libraries the analysed libraries
     * @param libraryData the directory of the library data, null when the run names none
     * @return the options with paths
     * @throws IllegalArgumentException if a placeholder is unknown, a library placeholder names no analysed library or
     *     several, or the library data placeholder is used without a directory
     */
    static String resolve(
            final String options, final String client, final List<Jar> libraries, final @Nullable String libraryData) {
        final Matcher matcher = PLACEHOLDER.matcher(options);
        final StringBuilder resolved = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(
                    resolved, Matcher.quoteReplacement(path(matcher.group(), client, libraries, libraryData)));
        }
        matcher.appendTail(resolved);
        return resolved.toString();
    }

    /**
     * Requires options to name no path: a jar is named by a placeholder, so the key never holds a tree or a user folder.
     *
     * @param options the options, {@code name:value} separated by {@code ;}
     * @throws IllegalArgumentException if a part of an option's value is an absolute path, a {@code file:} URI or a jar
     *     named other than by a placeholder
     */
    static void requireNoPath(final String options) {
        for (final String pair : options.split(";", -1)) {
            final int colon = pair.indexOf(':');
            if (colon < 0) {
                continue;
            }
            for (final String part : VALUE_PARTS.split(pair.substring(colon + 1), -1)) {
                final String named = part.strip();
                if (ABSOLUTE.matcher(named).matches()
                        || named.contains("file:")
                        || (named.endsWith(".jar")
                                && !PLACEHOLDER.matcher(named).matches())) {
                    throw new IllegalArgumentException(
                            "the option " + pair.substring(0, colon).strip()
                                    + " names the path " + part.strip() + "; name a jar by " + CLIENT + " or " + LIBRARY
                                    + "group:name}, so the key holds no path");
                }
            }
        }
    }

    /**
     * Requires options handed to the analysis to hold no placeholder: the analysis would compare class origins with a jar
     * named {@code {client}} and quietly match none.
     *
     * @param options the options
     * @throws IllegalArgumentException if a placeholder is left
     */
    static void requireResolved(final String options) {
        final Matcher left = PLACEHOLDER.matcher(options);
        if (left.find()) {
            throw new IllegalArgumentException("the call graph options still hold the placeholder " + left.group()
                    + "; the run resolves it to the jar the analysis reads (CallGraphRun.Jars#analysedOptions)");
        }
    }

    private static String path(
            final String placeholder,
            final String client,
            final List<Jar> libraries,
            final @Nullable String libraryData) {
        final String path;
        if (placeholder.equals(LIBRARY_DATA)) {
            if (libraryData == null) {
                throw new IllegalArgumentException("the call graph options name " + LIBRARY_DATA
                        + ", but the run names no library data directory (" + CallGraphRun.LIBRARY_DATA + ")");
            }
            path = libraryData;
        } else {
            path = jar(placeholder, client, libraries);
        }
        if (SEPARATORS.matcher(path).find()) {
            throw new IllegalArgumentException(
                    "the path " + path + " of " + placeholder + " holds a separator of the options (;|,[])");
        }
        return path;
    }

    private static String jar(final String placeholder, final String client, final List<Jar> libraries) {
        if (placeholder.equals(CLIENT)) {
            return client;
        }
        if (!placeholder.startsWith(LIBRARY)) {
            throw new IllegalArgumentException("unknown placeholder " + placeholder + " in the call graph options");
        }
        final String module = placeholder.substring(LIBRARY.length(), placeholder.length() - 1);
        if (module.chars().filter(c -> c == ':').count() != 1) {
            throw new IllegalArgumentException("the placeholder " + placeholder + " does not name group:name");
        }
        final List<String> matches = new ArrayList<>();
        for (final Jar library : libraries) {
            if (library.coordinate().startsWith(module + ":")) {
                matches.add(library.jar());
            }
        }
        if (matches.size() != 1) {
            throw new IllegalArgumentException(
                    "the placeholder " + placeholder + " names " + matches.size() + " analysed libraries, not one");
        }
        return matches.get(0);
    }
}
