package de.timscho.mccallgraphs.checks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The names of libraries that are public anyway: those with a public address, those in Gradle's own list of checksums,
 * and the solver, which is built from the commit the version catalogue names. Only these may stand as names in the list
 * of inputs of a graph. All sources are files of this repository.
 */
final class PublicNames {
    /** The address of a library in a Maven repository: group, name, version and file. */
    private static final Pattern ADDRESS =
            Pattern.compile("https://[^/\\s]+/([^\\s\"]+)/([^/\\s]+)/([^/\\s]+)/([^/\\s\"]+)");

    private static final Pattern CHECKSUMS = Pattern.compile(
            "<component group=\"([^\"]+)\" name=\"([^\"]+)\" version=\"([^\"]+)\"|<artifact name=\"([^\"]+)\"");

    private static final Pattern SOLVER = Pattern.compile("(?m)^tai-e = \"([0-9a-f]{40})\"$");

    private PublicNames() {}

    /** Reads lists with addresses, Gradle's list if the file is XML, and the version catalogue if it is TOML. */
    static Set<String> read(final List<Path> sources) throws IOException {
        final Set<String> names = new HashSet<>();
        for (final Path source : sources) {
            final String text = Files.readString(source);
            if (source.toString().endsWith(".xml")) {
                checksums(text, names);
            } else if (source.toString().endsWith(".toml")) {
                solver(text, names);
            } else {
                addresses(text, names);
            }
        }
        return names;
    }

    private static void addresses(final String text, final Set<String> names) {
        final Matcher found = ADDRESS.matcher(text);
        while (found.find()) {
            final String name = found.group(2);
            final String version = found.group(3);
            final String file = found.group(4);
            names.add(file);
            final List<String> groups = groups(found.group(1));
            for (final String group : groups) {
                final String head = group + ":" + name + ":" + version;
                names.add(head + "/" + file);
                final String plain = name + "-" + version + "-";
                if (file.startsWith(plain) && file.endsWith(".jar")) {
                    names.add(head + ":" + file.substring(plain.length(), file.length() - 4) + "/" + file);
                }
            }
        }
    }

    /** A repository may lie below the root of its host, so the group begins at any part of the path. */
    private static List<String> groups(final String path) {
        final String[] parts = path.split("/", -1);
        final Set<String> groups = new HashSet<>();
        for (int i = 0; i < parts.length; i++) {
            groups.add(String.join(".", Arrays.asList(parts).subList(i, parts.length)));
        }
        return List.copyOf(groups);
    }

    private static void checksums(final String text, final Set<String> names) {
        String head = "";
        final Matcher row = CHECKSUMS.matcher(text);
        while (row.find()) {
            if (row.group(4) == null) {
                head = row.group(1) + ":" + row.group(2) + ":" + row.group(3);
            } else {
                names.add(row.group(4));
                names.add(head + "/" + row.group(4));
            }
        }
    }

    private static void solver(final String text, final Set<String> names) {
        final Matcher commit = SOLVER.matcher(text);
        while (commit.find()) {
            names.add("Tai-e-" + commit.group(1) + ".jar");
        }
    }
}
