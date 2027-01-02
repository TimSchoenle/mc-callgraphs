package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/**
 * Shows that two jars of our fork of Tai-e are the same commit, compiled without and with debug data.
 *
 * <p>The sources of the commit are compiled twice by the compiler of the jars, once without {@code -g} and once with
 * it. Each class of the first folder must have the bytes it has in the old jar, each class of the second folder the
 * bytes it has in the new jar. So no difference between the jars is judged: both are explained by one set of sources.
 * What was not compiled from the sources must be equal in both jars, apart from the files named here.
 *
 * <p>It is one half of the proof for a row of {@link EqualKeyLines}. The other half is a full solve that gives the same
 * raw facts.
 */
final class ForkJarProof {

    /** What a run of the solver never reads, or only writes into its log. */
    private static final Set<String> NOT_READ =
            Set.of("META-INF/MANIFEST.MF", "META-INF/tai-e-build.properties", "COPYING", "COPYING.LESSER");

    private final NavigableSet<String> faults = new TreeSet<>();

    /**
     * Compares and ends with 1 if something differs or nothing was compared.
     *
     * @param arguments the old jar, the new jar, the folder compiled without {@code -g}, the folder compiled with it
     */
    public static void main(final String[] arguments) throws IOException {
        final ForkJarProof proof = new ForkJarProof();
        final int compared = proof.compare(
                jar(Path.of(arguments[0])),
                jar(Path.of(arguments[1])),
                folder(Path.of(arguments[2])),
                folder(Path.of(arguments[3])));
        proof.faults.forEach(fault -> System.out.println("DIFFERS " + fault));
        System.out.println("fork jar: " + compared + " compared, " + proof.faults.size() + " faults");
        System.exit(compared > 0 && proof.faults.isEmpty() ? 0 : 1);
    }

    /** What is not explained, so far. */
    NavigableSet<String> faults() {
        return this.faults;
    }

    /** Compares both jars, each given as its files by name, with what the sources give; returns the files looked at. */
    int compare(
            final Map<String, byte[]> old,
            final Map<String, byte[]> now,
            final Map<String, byte[]> plain,
            final Map<String, byte[]> debug) {
        if (plain.isEmpty() || !plain.keySet().equals(debug.keySet())) {
            this.faults.add("the two folders do not hold the same classes");
        }
        this.compiled("old", old, plain);
        this.compiled("new", now, debug);
        final Set<String> names = new TreeSet<>(old.keySet());
        names.addAll(now.keySet());
        for (final String name : names) {
            if (!plain.containsKey(name) && !NOT_READ.contains(name) && !sameFile(name, old.get(name), now.get(name))) {
                this.faults.add(name);
            }
        }
        return names.size();
    }

    private void compiled(final String which, final Map<String, byte[]> jar, final Map<String, byte[]> classes) {
        classes.forEach((name, content) -> {
            if (!Arrays.equals(content, jar.get(name))) {
                this.faults.add(which + " jar: " + name + " is not what the sources give");
            }
        });
    }

    /** Equal bytes, or in a YAML file the same lines: a checkout on Windows gives it other line ends. */
    private static boolean sameFile(final String name, final byte @Nullable [] old, final byte @Nullable [] now) {
        if (old == null || now == null) {
            return false;
        }
        return Arrays.equals(old, now) || (name.endsWith(".yaml") && lines(old).equals(lines(now)));
    }

    private static String lines(final byte[] text) {
        return new String(text, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static Map<String, byte[]> jar(final Path path) throws IOException {
        final Map<String, byte[]> files = new TreeMap<>();
        try (ZipFile jar = new ZipFile(path.toFile())) {
            for (final ZipEntry entry : jar.stream().toList()) {
                if (!entry.isDirectory()) {
                    files.put(
                            entry.getName(),
                            Objects.requireNonNull(jar.getInputStream(entry)).readAllBytes());
                }
            }
        }
        return files;
    }

    private static Map<String, byte[]> folder(final Path path) throws IOException {
        final Map<String, byte[]> files = new TreeMap<>();
        try (Stream<Path> found = Files.walk(path)) {
            for (final Path file : found.filter(Files::isRegularFile).toList()) {
                files.put(path.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return files;
    }
}
