package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Fetcher;
import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/**
 * The jars a solve runs with, in the order of its class path.
 *
 * <p>The module that gets the files is not among them. It is done before the solve starts, and the key names by
 * checksum what it brought.
 *
 * <p>The key names each jar and not their order. So no start is written where another order could load another class: a
 * class that two jars hold with different content must come from the jar of Tai-e, which replaces some classes of Soot on
 * purpose.
 */
final class SolverJars {

    private static final String TAIE = "pascal/taie/Main.class";
    private static final String CLASS = ".class";

    /** Describes a module; on a class path no machine reads it. */
    private static final String MODULE = "module-info.class";

    private SolverJars() {}

    /** The jars of this program without the one that gets the files. */
    static List<Path> ofThisProgram() throws IOException, RefusedException {
        final Path fetch = jarOf(Fetcher.class);
        final List<Path> found = new ArrayList<>();
        for (final String one : System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator), -1)) {
            final Path jar = Path.of(one).toAbsolutePath().normalize();
            if (!Files.isRegularFile(jar)) {
                throw new RefusedException(Fault.Kind.SOLVER, "no jar on the class path: " + jar);
            }
            if (!Files.isSameFile(jar, fetch)) {
                found.add(jar);
            }
        }
        // A system may name the files of a folder in any order.
        final List<Path> jars = found.stream()
                .sorted(Comparator.comparing(jar -> String.valueOf(jar.getFileName())))
                .toList();
        requireOneMeaning(jars);
        return jars;
    }

    /** The jar with the solver itself. */
    static Path own() throws RefusedException {
        return jarOf(RunAccess.class);
    }

    private static Path jarOf(final Class<?> type) throws RefusedException {
        final Path jar = placeOf(type);
        if (!Files.isRegularFile(jar)) {
            throw new RefusedException(Fault.Kind.SOLVER, "the solver must run from its jars and not from a folder");
        }
        return jar;
    }

    /** The jar a class comes from; in a test it is a folder. */
    static Path placeOf(final Class<?> type) throws RefusedException {
        final CodeSource source = type.getProtectionDomain().getCodeSource();
        try {
            return Path.of(source.getLocation().toURI());
        } catch (final URISyntaxException e) {
            throw new RefusedException(Fault.Kind.SOLVER, "the place of the solver is no path: " + e.getMessage());
        }
    }

    /**
     * Requires that each class two jars hold with different content comes from the jar of Tai-e.
     *
     * @throws RefusedException naming each class of which the order of the jars decides
     */
    static void requireOneMeaning(final List<Path> jars) throws IOException, RefusedException {
        final Path taie = withTaie(jars);
        final Map<String, First> first = new HashMap<>();
        final List<String> faults = new ArrayList<>();
        for (final Path jar : jars) {
            for (final ZipEntry entry : classes(jar)) {
                final First before = first.putIfAbsent(entry.getName(), new First(jar, entry.getCrc()));
                if (before != null
                        && before.sum() != entry.getCrc()
                        && !before.jar().equals(taie)) {
                    faults.add("the order of the jars decides which " + entry.getName() + " is loaded: "
                            + before.jar().getFileName() + " or " + jar.getFileName());
                }
            }
        }
        if (!faults.isEmpty()) {
            throw new RefusedException(Fault.Kind.SOLVER, faults);
        }
    }

    /** The jar a class is loaded from, and the checksum of the class there. */
    private record First(Path jar, long sum) {}

    private static @Nullable Path withTaie(final List<Path> jars) throws IOException {
        for (final Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                if (zip.getEntry(TAIE) != null) {
                    return jar;
                }
            }
        }
        return null;
    }

    private static List<ZipEntry> classes(final Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.stream()
                    .filter(entry ->
                            entry.getName().endsWith(CLASS) && !entry.getName().endsWith(MODULE))
                    .<ZipEntry>map(entry -> entry)
                    .toList();
        }
    }
}
