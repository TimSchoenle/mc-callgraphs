package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The jars as the client's virtual machine sees them. From a multi-release jar (manifest {@code Multi-Release: true})
 * a virtual machine of Java N loads each class from the highest {@code META-INF/versions/M} with M not above N that has
 * it, else from the root. The analysis and the other readers of the jars read the root only, so they are given a copy in
 * which the versions are merged into the root; which entry counts is the JDK's own answer ({@link
 * JarFile#versionedStream}).
 *
 * <p>A copy holds, under each name, the bytes that virtual machine reads there. Its entries are in the order of their
 * names and carry one fixed time, so jars of equal entries give equal copies. It leaves out {@code META-INF/versions}, the module descriptor (the class path reads
 * none) and the signature files, which no longer match. A jar that is no multi-release jar is used as it is.
 */
final class MultiReleaseJars {

    /** The directory under the scratch directory that holds the copies, one directory per position on the class path. */
    static final String DIRECTORY = "multi-release";

    private static final String PENDING = ".pending";
    private static final String MODULE_DESCRIPTOR = "module-info.class";
    private static final Pattern SIGNATURE =
            Pattern.compile("META-INF/(?:[^/]+\\.(?:SF|RSA|DSA|EC)|SIG-[^/]*)", Pattern.CASE_INSENSITIVE);

    /** The time of every entry of a copy: the earliest one the jar format can write without an extended field. */
    private static final LocalDateTime NO_TIME = LocalDateTime.of(1980, 1, 1, 0, 0);

    private MultiReleaseJars() {}

    /**
     * Returns the jars as a virtual machine of a Java release reads them.
     *
     * @param jars the jars
     * @param javaRelease the feature number of the client's Java release
     * @param work the scratch directory the copies go to
     * @return per jar, in the same order, the jar itself or the copy of a multi-release jar
     * @throws IllegalArgumentException if the Java release is not positive
     * @throws IllegalStateException if a jar's manifest and the JDK disagree on whether it is a multi-release jar
     * @throws IOException if a jar cannot be read or a copy cannot be written
     */
    static List<Path> views(final List<Path> jars, final int javaRelease, final Path work) throws IOException {
        final Path directory = work.resolve(DIRECTORY);
        final List<Path> views = new ArrayList<>(jars.size());
        for (int index = 0; index < jars.size(); index++) {
            // Two jars may share a file name.
            views.add(view(jars.get(index), javaRelease, directory.resolve(Integer.toString(index))));
        }
        return List.copyOf(views);
    }

    /**
     * Returns a jar as a virtual machine of a Java release reads it.
     *
     * @param jar the jar
     * @param javaRelease the feature number of the client's Java release
     * @param directory the directory a copy goes to, under the jar's own file name
     * @return the jar itself or the copy of a multi-release jar
     * @throws IllegalArgumentException if the Java release is not positive
     * @throws IllegalStateException if the manifest and the JDK disagree on whether it is a multi-release jar
     * @throws IOException if the jar cannot be read or the copy cannot be written
     */
    static Path view(final Path jar, final int javaRelease, final Path directory) throws IOException {
        final Runtime.Version version = Runtime.Version.parse(Integer.toString(javaRelease));
        try (JarFile file = new JarFile(jar.toFile(), false, ZipFile.OPEN_READ, version)) {
            requireAgreement(jar, file);
            if (!file.isMultiRelease()) {
                return jar;
            }
            final Path copy = directory.resolve(jar.getFileName().toString());
            write(file, copy);
            return copy;
        }
    }

    /**
     * Requires the JDK to treat the jar as its manifest says. It does not when the attribute is written in a form the
     * JDK does not accept, or when a property of this virtual machine switches multi-release jars off or forces them.
     */
    private static void requireAgreement(final Path jar, final JarFile file) throws IOException {
        final Manifest manifest = file.getManifest();
        final String value =
                manifest == null ? null : manifest.getMainAttributes().getValue("Multi-Release");
        final boolean stated = value != null && "true".equalsIgnoreCase(value.strip());
        if (stated != file.isMultiRelease()) {
            throw new IllegalStateException("the manifest of " + jar.getFileName() + " says Multi-Release: " + value
                    + ", but the JDK reads the jar as " + (file.isMultiRelease() ? "a" : "no") + " multi-release jar");
        }
    }

    private static void write(final JarFile file, final Path copy) throws IOException {
        final NavigableMap<String, JarEntry> entries = new TreeMap<>();
        for (final JarEntry entry : (Iterable<JarEntry>) file.versionedStream()::iterator) {
            final String name = entry.getName();
            if (!entry.isDirectory()
                    && !name.equals(MODULE_DESCRIPTOR)
                    && !SIGNATURE.matcher(name).matches()) {
                entries.put(name, entry);
            }
        }
        Files.createDirectories(copy.toAbsolutePath().getParent());
        // A run that ends while it writes must not leave a jar of half the classes under the copy's name.
        final Path pending = copy.resolveSibling(copy.getFileName() + PENDING);
        try (OutputStream target = Files.newOutputStream(pending);
                ZipOutputStream out = new ZipOutputStream(target)) {
            for (final Map.Entry<String, JarEntry> entry : entries.entrySet()) {
                final ZipEntry written = new ZipEntry(entry.getKey());
                written.setTimeLocal(NO_TIME);
                out.putNextEntry(written);
                try (InputStream in = file.getInputStream(entry.getValue())) {
                    in.transferTo(out);
                }
                out.closeEntry();
            }
        }
        Files.move(pending, copy, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
