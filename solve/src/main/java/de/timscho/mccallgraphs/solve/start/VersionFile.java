package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Checksum;
import de.timscho.mccallgraphs.fetch.WantedFile;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * What Mojang's lists say about the files of a version: the list of versions, the version's own file and the list of
 * Java runtimes. They give SHA-1 only.
 *
 * <p>The analysis reads the game as it starts on Windows, whatever computer it runs on. So a library is taken if its
 * rules allow Windows. One more is taken: a library that the rules give to another system and whose name has no
 * classifier. It holds classes the game's code names, and without them the analysis would not know these names.
 */
final class VersionFile {

    private static final String SYSTEM = "windows";
    private static final String RUNTIME_SYSTEM = "windows-x64";
    private static final int COORDINATE_WITHOUT_CLASSIFIER = 3;

    private VersionFile() {}

    /**
     * A file a list names.
     *
     * @param role what it is for
     * @param name its name in the inputs of a version
     * @param wanted where it is and how it is checked
     */
    record Listed(InputFile.Role role, String name, WantedFile wanted) {}

    /**
     * A file that another list names without its size.
     *
     * @param address where it is
     * @param checksum its checksum
     */
    record Pointer(URI address, Checksum checksum) {}

    /** Where the version's own file is, by the list of versions. */
    static Pointer pointer(final Json versions, final String version) throws RefusedException {
        for (final Json one : versions.at("versions").elements()) {
            if (one.at("id").text().equals(version)) {
                return new Pointer(address(one), checksum(one));
            }
        }
        throw new RefusedException(Fault.Kind.GAME_FILE, "the list of versions does not name " + version);
    }

    /** The client, the server and the libraries: first those without a rule, then the others, each as in the file. */
    static List<Listed> files(final Json file, final String version) throws RefusedException {
        final List<Listed> files = new ArrayList<>();
        final Json downloads = file.at("downloads");
        files.add(new Listed(InputFile.Role.CLIENT, "client", wanted(downloads.at("client"), "the client")));
        files.add(new Listed(InputFile.Role.SERVER, "server", wanted(downloads.at("server"), "the server")));
        final List<Listed> withRules = new ArrayList<>();
        for (final Json library : file.at("libraries").elements()) {
            final String name = library.at("name").text();
            if (library.at("natives").exists()
                    || library.at("downloads", "classifiers").exists()) {
                throw new RefusedException(
                        Fault.Kind.GAME_FILE,
                        version + " lists its libraries in the old form, which this program does not know: " + name);
            }
            final List<Json> rules = library.at("rules").elements();
            if (isForWindows(rules) || name.split(":", -1).length == COORDINATE_WITHOUT_CLASSIFIER) {
                final Listed listed =
                        new Listed(InputFile.Role.LIBRARY, name, wanted(library.at("downloads", "artifact"), name));
                (rules.isEmpty() ? files : withRules).add(listed);
            }
        }
        files.addAll(withRules);
        return List.copyOf(files);
    }

    /** The list of the files of the Java runtime the version starts with, by the list of runtimes. */
    static WantedFile runtime(final Json runtimes, final Json file) throws RefusedException {
        final String component = file.at("javaVersion", "component").text();
        final List<Json> found = runtimes.at(RUNTIME_SYSTEM, component).elements();
        if (found.size() != 1) {
            throw new RefusedException(
                    Fault.Kind.GAME_FILE,
                    found.size() + " Java runtimes named '" + component + "' for " + RUNTIME_SYSTEM
                            + " instead of one");
        }
        return wanted(found.getFirst().at("manifest"), "the Java runtime " + component);
    }

    /** The two files of the runtime the analysis reads. */
    static List<Listed> ofRuntime(final Json files) throws RefusedException {
        final List<Listed> wanted = new ArrayList<>();
        for (final String name : List.of("lib/modules", "release")) {
            final Json one = files.at("files", name, "downloads", "raw");
            wanted.add(new Listed(InputFile.Role.RUNTIME, name, wanted(one, "the runtime's " + name)));
        }
        return List.copyOf(wanted);
    }

    /** Whether the rules allow Windows: the last rule that speaks about it decides, and no rule at all allows it. */
    private static boolean isForWindows(final List<Json> rules) throws RefusedException {
        boolean allowed = rules.isEmpty();
        for (final Json rule : rules) {
            final Json system = rule.at("os");
            final List<String> conditions = new ArrayList<>(rule.names());
            system.names().forEach(name -> conditions.add("os." + name));
            conditions.removeAll(List.of("action", "os", "os.name"));
            if (!conditions.isEmpty()) {
                throw new RefusedException(
                        Fault.Kind.GAME_FILE,
                        "a library depends on something this program does not know: " + conditions);
            }
            if (!system.exists() || system.at("name").text().equals(SYSTEM)) {
                allowed = rule.at("action").text().equals("allow");
            }
        }
        return allowed;
    }

    private static WantedFile wanted(final Json one, final String what) throws RefusedException {
        if (!one.at("size").isWholeNumber()) {
            throw new RefusedException(Fault.Kind.GAME_FILE, "no file with a size for " + what);
        }
        return new WantedFile(address(one), one.at("size").number(), List.of(checksum(one)));
    }

    private static URI address(final Json one) throws RefusedException {
        try {
            return URI.create(one.at("url").text());
        } catch (final IllegalArgumentException e) {
            throw new RefusedException(Fault.Kind.GAME_FILE, "no address: " + e.getMessage());
        }
    }

    private static Checksum checksum(final Json one) throws RefusedException {
        try {
            return Checksum.sha1(one.at("sha1").text());
        } catch (final IllegalArgumentException e) {
            throw new RefusedException(Fault.Kind.GAME_FILE, String.valueOf(e.getMessage()));
        }
    }
}
