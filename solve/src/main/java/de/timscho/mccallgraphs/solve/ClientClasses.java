package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import pascal.taie.language.classes.JClass;

/**
 * The client's classes: those whose class file is in the client jar. The analysis counts every class outside the JDK as
 * an application class, the client's libraries too, so its own flag does not tell the client's classes apart.
 */
final class ClientClasses {

    private static final String CLASS_FILE = ".class";

    /** The binary names of the jar's class files, as the analysis names its classes. */
    private final Set<String> names;

    private ClientClasses(final Set<String> names) {
        this.names = names;
    }

    /**
     * Reads the class files of the client jar.
     *
     * @param jar the client jar
     * @return the client's classes
     * @throws IOException if the jar cannot be read
     */
    static ClientClasses of(final Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return new ClientClasses(zip.stream()
                    .map(ZipEntry::getName)
                    .filter(name -> name.endsWith(CLASS_FILE))
                    .map(name -> name.substring(0, name.length() - CLASS_FILE.length())
                            .replace('/', '.'))
                    .collect(Collectors.toUnmodifiableSet()));
        }
    }

    /**
     * Returns whether a class is one of the client's.
     *
     * @param type a class of the analysis
     * @return whether the client jar has its class file
     */
    boolean contains(final JClass type) {
        return this.names.contains(type.getName());
    }

    /** Returns whether a class is one of the client's, asked by its internal name, with slashes. */
    boolean containsInternalName(final String name) {
        return this.names.contains(name.replace('/', '.'));
    }

    /**
     * Returns the client's classes inside the scopes.
     *
     * @param scopes internal name prefixes
     * @return the binary names of the client's classes whose internal name starts with one of the scopes
     * @throws IllegalStateException if a scope matches no class of the client
     */
    Set<String> inScopes(final List<String> scopes) {
        final Set<String> scoped = new HashSet<>();
        final List<String> unmatched = new ArrayList<>();
        for (final String scope : scopes) {
            // The analysis names a class by its binary name, the scopes are internal name prefixes.
            final String prefix = scope.replace('/', '.');
            final List<String> matched =
                    this.names.stream().filter(name -> name.startsWith(prefix)).toList();
            if (matched.isEmpty()) {
                unmatched.add(scope);
            }
            scoped.addAll(matched);
        }
        if (!unmatched.isEmpty()) {
            throw new IllegalStateException("fingerprint scopes match no class of the client jar: " + unmatched);
        }
        return Set.copyOf(scoped);
    }
}
