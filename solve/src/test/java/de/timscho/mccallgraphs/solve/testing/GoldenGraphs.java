package de.timscho.mccallgraphs.solve.testing;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;

/**
 * Records the call graphs a graph test wrote as golden files, or compares them with the recorded ones.
 *
 * <p>It lives in a {@code de.timscho.mccallgraphs.solve.testing} package so that the build's extension autodetection (limited to
 * that package) registers it for every test class of this module through its service file, leaving the tests
 * themselves unchanged.
 *
 * <p>After each test (instance {@link TempDir} fields) and after each class (static {@link TempDir} fields), every
 * directory under a temporary directory that holds a {@code key.txt} and a {@code summary.txt} is a call graph, named by
 * its path under the temporary directory. A fixture is {@code <test class>/<test method>}, with {@value #STATIC} in
 * place of the test method for a static directory. Every graph file except {@code key.txt} (its lines name the run's
 * temporary paths) is a golden file.
 *
 * <p>When the environment variable {@value #WRITE} names a directory, each graph's golden files are copied to
 * {@code <that directory>/<fixture>/<graph path>}. Otherwise every fixture is compared with its recording under the
 * test resource directory {@value #GOLDEN}: the graphs it produced must be exactly the recorded graphs, each with
 * exactly the recorded file names and each file equal byte for byte. A fixture without a recording fails if it produced
 * a graph; a fixture without a temporary directory produced no graph, so a recording under its name fails; a test
 * class path without the directory {@value #GOLDEN} fails, as it would leave every fixture uncompared.
 */
public final class GoldenGraphs implements AfterEachCallback, AfterAllCallback {

    /** The environment variable naming the directory the golden graphs are written to. */
    static final String WRITE = "MC_CALLGRAPHS_GOLDEN_WRITE";

    /** The test resource directory holding the recorded golden graphs. */
    static final String GOLDEN = "golden";

    private static final String KEY = "key.txt";

    private static final String SUMMARY = "summary.txt";

    /**
     * The fixture name of a class's static temporary directories, under the class's directory: {@code static} is a
     * reserved word of Java, so no test method of the class has that name and its instance fixtures stay apart.
     */
    static final String STATIC = "static";

    @Override
    public void afterEach(final ExtensionContext context) throws IOException {
        final Object instance = context.getRequiredTestInstance();
        final String fixture = fixture(
                context.getRequiredTestClass().getSimpleName(),
                context.getRequiredTestMethod().getName());
        check(fixture, temporaryDirectories(context.getRequiredTestClass(), instance));
    }

    @Override
    public void afterAll(final ExtensionContext context) throws IOException {
        check(
                fixture(context.getRequiredTestClass().getSimpleName(), STATIC),
                temporaryDirectories(context.getRequiredTestClass(), null));
    }

    /**
     * The name of a fixture.
     *
     * @param testClass the simple name of the test class
     * @param method the test method's name, or {@value #STATIC} for the class's static temporary directories
     * @return {@code <test class>/<method>}
     */
    static String fixture(final String testClass, final String method) {
        return testClass + "/" + method;
    }

    /** Records or compares the graphs of one fixture, by the mode {@value #WRITE} selects. */
    private static void check(final String fixture, final List<Path> temporaries) throws IOException {
        check(fixture, temporaries, System.getenv(WRITE), GoldenGraphs.class.getClassLoader());
    }

    /**
     * Records or compares the graphs of one fixture.
     *
     * <p>A fixture without temporary directories is compared too: it produced no graph, so a recording under its name
     * is stale and fails.
     *
     * @param fixture the fixture
     * @param temporaries the temporary directories the fixture's graphs were written under, possibly none
     * @param target the directory to record into, or null to compare
     * @param loader the class loader of the test class path holding the recordings
     * @throws AssertionError in compare mode, naming every difference from the recording
     */
    static void check(final String fixture, final List<Path> temporaries, final String target, final ClassLoader loader)
            throws IOException {
        if (target != null) {
            for (final Path temporary : temporaries) {
                record(temporary, Path.of(target).resolve(fixture));
            }
            return;
        }
        compare(fixture, temporaries, recorded(loader, fixture));
    }

    /** The values of the class's {@link TempDir} fields: the static ones for no instance, else the instance ones. */
    private static List<Path> temporaryDirectories(final Class<?> type, final Object instance) {
        final List<Path> directories = new ArrayList<>();
        for (final Field field : type.getDeclaredFields()) {
            if (!field.isAnnotationPresent(TempDir.class)
                    || Modifier.isStatic(field.getModifiers()) != (instance == null)) {
                continue;
            }
            try {
                field.setAccessible(true);
                final Object value = field.get(instance);
                if (value instanceof Path path) {
                    directories.add(path);
                }
            } catch (final IllegalAccessException e) {
                throw new IllegalStateException("cannot read the temporary directory " + field, e);
            }
        }
        return directories;
    }

    /** The graph directories under a root, a directory with a summary (and, when produced, a key) being one graph. */
    private static List<Path> graphs(final Path root, final boolean produced) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(directory -> Files.isRegularFile(directory.resolve(SUMMARY))
                            && (!produced || Files.isRegularFile(directory.resolve(KEY))))
                    .sorted()
                    .toList();
        }
    }

    /** A graph's path under its root, with forward slashes. */
    private static String name(final Path root, final Path graph) {
        return root.relativize(graph).toString().replace('\\', '/');
    }

    /** The golden file names of one graph directory: its regular files except the key. */
    private static SortedSet<String> goldenFiles(final Path graph) throws IOException {
        try (Stream<Path> files = Files.list(graph)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .filter(file -> !file.equals(KEY))
                    .collect(TreeSet::new, TreeSet::add, TreeSet::addAll);
        }
    }

    private static void record(final Path temporary, final Path fixture) throws IOException {
        for (final Path graph : graphs(temporary, true)) {
            final Path golden = fixture.resolve(name(temporary, graph));
            Files.createDirectories(golden);
            for (final String file : goldenFiles(graph)) {
                Files.copy(graph.resolve(file), golden.resolve(file), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * The recorded directory of a fixture under the golden root of a class path.
     *
     * @param loader the class loader of the test class path
     * @param fixture the fixture
     * @return the fixture's directory, or null when the fixture has no recording
     * @throws IllegalStateException if the class path holds no golden root, which would leave every fixture uncompared
     */
    static Path recorded(final ClassLoader loader, final String fixture) {
        final URL url = loader.getResource(GOLDEN);
        if (url == null) {
            throw new IllegalStateException("the class path holds no golden root resource " + GOLDEN
                    + ", so the call graphs of " + fixture + " cannot be compared");
        }
        final Path root;
        try {
            root = Path.of(url.toURI());
        } catch (final URISyntaxException e) {
            throw new IllegalStateException("cannot locate the golden root at " + url, e);
        }
        final Path directory = root.resolve(fixture);
        return Files.isDirectory(directory) ? directory : null;
    }

    /**
     * Asserts that a fixture produced exactly its recorded graphs, file names and bytes.
     *
     * @param fixture the fixture, named in the failure
     * @param temporaries the temporary directories the fixture's graphs were written under
     * @param golden the fixture's recorded directory, or null when the fixture has no recording, which fails every
     *     graph it produced
     * @throws AssertionError naming every difference
     */
    static void compare(final String fixture, final List<Path> temporaries, final Path golden) throws IOException {
        final List<String> differences = new ArrayList<>();
        final SortedSet<String> expected = new TreeSet<>();
        if (golden != null) {
            for (final Path graph : graphs(golden, false)) {
                expected.add(name(golden, graph));
            }
        }
        final SortedSet<String> produced = new TreeSet<>();
        for (final Path temporary : temporaries) {
            for (final Path graph : graphs(temporary, true)) {
                final String name = name(temporary, graph);
                if (!produced.add(name)) {
                    differences.add("graph " + name + " produced twice");
                } else if (expected.contains(name)) {
                    compareGraph(name, graph, golden.resolve(name), differences);
                }
            }
        }
        unmatched("graph ", expected, produced, differences);
        if (!differences.isEmpty()) {
            final String recording = golden == null ? "their missing recording under " + GOLDEN : golden.toString();
            throw new AssertionError("the call graphs of " + fixture + " differ from " + recording + ":\n  "
                    + String.join("\n  ", differences));
        }
    }

    /** Adds a difference per name recorded but not produced, and per name produced but not recorded. */
    private static void unmatched(
            final String prefix,
            final SortedSet<String> expected,
            final SortedSet<String> produced,
            final List<String> differences) {
        for (final String name : expected) {
            if (!produced.contains(name)) {
                differences.add(prefix + name + " recorded but not produced");
            }
        }
        for (final String name : produced) {
            if (!expected.contains(name)) {
                differences.add(prefix + name + " produced but not recorded");
            }
        }
    }

    private static void compareGraph(
            final String name, final Path graph, final Path golden, final List<String> differences) throws IOException {
        final SortedSet<String> expected = goldenFiles(golden);
        final SortedSet<String> produced = goldenFiles(graph);
        for (final String file : produced) {
            if (!expected.contains(file)) {
                differences.add(name + "/" + file + " produced but not recorded");
            } else if (Files.mismatch(graph.resolve(file), golden.resolve(file)) != -1L) {
                differences.add(name + "/" + file + " differs from its recording");
            }
        }
        for (final String file : expected) {
            if (!produced.contains(file)) {
                differences.add(name + "/" + file + " recorded but not produced");
            }
        }
    }
}
