package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;

/**
 * Runs a fixture under the checked-in profile's options (the fixtures use the final options, no fixture profile
 * of their own). The final options fold the client-side getter's tests and the {@code instanceof} tests of the classes
 * without an instance ({@code instance-of-fold:true}), and name jars by placeholders ({@link ProfilePaths}). So a fixture
 * client gets a class {@code ProfilePremises} in the main class's package: a client-side getter in the form the fold
 * reads (a private final boolean returned by its owner), one test of its result and one {@code instanceof} test of the
 * server getter's return type, so both folds have their test. Nothing calls the class, so the graph reaches none of it.
 * The placeholders resolve as in a run: {@code {client}} to the jar the analysis reads (the folded copy), and the one
 * library placeholder of the profile, {@code {lib:com.mojang:authlib}}, to an empty stand-in jar, as no fixture has that
 * library: the option then names a jar that holds no class, as for a client whose libraries hold no such entry; and
 * {@code {libraries}} to the library notes, pinned to the Java of the tests ({@link #LIBRARY_NOTES}).
 */
final class FinalProfile {

    /** The coordinate of the library the profile's placeholder names, with the stand-in's version and file. */
    private static final String AUTHLIB = "com.mojang:authlib:stand-in/authlib.jar";

    /**
     * The library notes of this module. They accept one Java runtime, the one a game ships with, and the option
     * {@code reflection-client-jars} switches itself off on every other. A test analyses the Java it runs on, so it gets
     * a copy of the notes that accepts {@link #TEST_JAVA} instead. The notes of a real run stay as they are.
     */
    static final Path LIBRARY_NOTES = Path.of("libraries");

    /**
     * SHA-256 of {@code lib/modules} of the one Java the graphs of these tests are recorded with: Temurin 25.0.5+8 for
     * Windows. Its use of reflection was checked. Never pin another one here without that check.
     */
    private static final String TEST_JAVA = "1cb0e9773730b32bf5929cdcb2a91a1ff54ba87ade9d26c508edc15cf5f264ba";

    private static final String PREMISES = "ProfilePremises";

    private FinalProfile() {}

    /** The options of the checked-in profile {@code profiles/client.properties}. */
    static String options() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        return profile.getProperty("options");
    }

    /**
     * Analyses a fixture client under options that hold the profile's placeholders and fold option: the client with its
     * {@code ProfilePremises} class, the placeholders resolved, the premises' getter as the client-side getter.
     *
     * @param serverGetter the fixture's server getter, a method key {@code owner#name()Ltype;} of a nested or top-level
     *     class of the main class's package
     */
    static void analyse(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final List<String> key)
            throws IOException {
        analyse(
                out,
                work,
                client,
                libraries,
                main,
                entries,
                roots,
                scopes,
                options,
                serverGetter,
                key,
                notesForTheTests(work));
    }

    /** As above, with library notes of the caller's choice. */
    static void analyse(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final List<String> key,
            final Path notes)
            throws IOException {
        final String pkg = main.substring(0, main.lastIndexOf('.'));
        final Path premised = withPremises(
                client, work.resolveSibling(work.getFileName() + "-premises"), pkg, serverType(serverGetter));
        final String getter = pkg.replace('.', '/') + "/" + PREMISES + "#isClientSide()Z";
        CallGraphRun.analyse(
                out,
                work,
                premised,
                libraries,
                main,
                entries,
                roots,
                scopes,
                resolve(options, CallGraphRun.analysedClient(premised, work, getter), work, notes),
                serverGetter,
                getter,
                key);
    }

    /**
     * Options with their placeholders resolved for a fixture run that reads the client from {@code analysed}.
     *
     * @param options the options
     * @param analysed the jar the analysis reads the client from
     * @param work the run's scratch directory, which receives the stand-in jar
     */
    static String resolve(final String options, final Path analysed, final Path work) throws IOException {
        return resolve(options, analysed, work, notesForTheTests(work));
    }

    private static String resolve(final String options, final Path analysed, final Path work, final Path notes)
            throws IOException {
        final Path standIn = work.resolveSibling(work.getFileName() + "-authlib.jar");
        if (!Files.exists(standIn)) {
            Files.createDirectories(standIn.getParent());
            try (OutputStream file = Files.newOutputStream(standIn);
                    JarOutputStream empty = new JarOutputStream(file)) {
                empty.finish();
            }
        }
        return ProfilePaths.resolve(
                options,
                analysed.toString(),
                List.of(new ProfilePaths.Jar(AUTHLIB, standIn.toString())),
                notes.toAbsolutePath().toString());
    }

    /** A copy of the library notes beside the run's scratch directory that accepts the Java of the tests. */
    private static Path notesForTheTests(final Path work) throws IOException {
        requireTestJava(Path.of(System.getProperty("java.home"), "lib", "modules"));
        final Path copy = work.resolveSibling(work.getFileName() + "-library-notes");
        try (Stream<Path> files = Files.walk(LIBRARY_NOTES)) {
            for (final Path file : files.toList()) {
                final Path to = copy.resolve(LIBRARY_NOTES.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(to);
                } else {
                    Files.copy(file, to, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        final Path pin = copy.resolve("jdk").resolve("mixer.pin");
        final List<String> lines = Files.readAllLines(pin, StandardCharsets.UTF_8);
        if (lines.stream().filter(line -> !line.startsWith("#")).count() != 1) {
            throw new IllegalStateException(pin + " does not name exactly one Java");
        }
        Files.write(
                pin,
                lines.stream()
                        .map(line -> line.startsWith("#") ? line : TEST_JAVA)
                        .toList());
        return copy;
    }

    /** Refuses every Java but the one the graphs are recorded with. */
    static void requireTestJava(final Path modules) throws IOException {
        final String found = SolvedGraphFile.sha256(Files.readAllBytes(modules));
        if (!found.equals(TEST_JAVA)) {
            throw new IllegalStateException("these tests need Temurin 25.0.5+8 for Windows, whose lib/modules has the"
                    + " SHA-256 " + TEST_JAVA + "; " + modules + " has " + found);
        }
    }

    /** The source name of the server getter's return type. */
    private static String serverType(final String serverGetter) {
        final String descriptor = serverGetter.substring(serverGetter.indexOf(')') + 1);
        if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) {
            throw new IllegalArgumentException("not a getter of a class: " + serverGetter);
        }
        return descriptor
                .substring(1, descriptor.length() - 1)
                .replace('/', '.')
                .replace('$', '.');
    }

    /** A copy of the client jar with the premises class compiled against it. */
    private static Path withPremises(final Path client, final Path scratch, final String pkg, final String server)
            throws IOException {
        final Path sources = Files.createDirectories(scratch.resolve("src"));
        final Path classes = Files.createDirectories(scratch.resolve("classes"));
        final Path source = Files.writeString(
                sources.resolve(PREMISES + ".java"),
                """
                package %s;

                public final class %s {
                    private final boolean clientSide;

                    %s(final boolean clientSide) { this.clientSide = clientSide; }

                    public boolean isClientSide() { return this.clientSide; }

                    static int fold(final %s level, final Object server) {
                        int folded = level.isClientSide() ? 1 : 2;
                        if (server instanceof %s) { folded++; }
                        return folded;
                    }
                }
                """.formatted(pkg, PREMISES, PREMISES, PREMISES, server),
                StandardCharsets.UTF_8);
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(
                                null,
                                null,
                                null,
                                "-g",
                                "-cp",
                                client.toString(),
                                "-d",
                                classes.toString(),
                                source.toString()))
                .as("the premises class compiles against the fixture")
                .isZero();
        final Path jar = scratch.resolve(client.getFileName());
        try (JarFile original = new JarFile(client.toFile());
                OutputStream file = Files.newOutputStream(jar);
                JarOutputStream copy = new JarOutputStream(file)) {
            final Enumeration<JarEntry> entries = original.entries();
            while (entries.hasMoreElements()) {
                final JarEntry entry = entries.nextElement();
                copy.putNextEntry(new JarEntry(entry.getName()));
                try (InputStream in = original.getInputStream(entry)) {
                    in.transferTo(copy);
                }
                copy.closeEntry();
            }
            try (Stream<Path> walk = Files.walk(classes)) {
                for (final Path compiled :
                        walk.filter(Files::isRegularFile).sorted().toList()) {
                    copy.putNextEntry(
                            new JarEntry(classes.relativize(compiled).toString().replace('\\', '/')));
                    copy.write(Files.readAllBytes(compiled));
                    copy.closeEntry();
                }
            }
        }
        return jar;
    }
}
