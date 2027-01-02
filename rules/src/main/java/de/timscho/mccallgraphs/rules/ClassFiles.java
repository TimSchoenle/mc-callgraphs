package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The class files of the program and its libraries: the first one of a name, and none that the runtime has, too. */
final class ClassFiles {
    private static final String CLASS = ".class";

    private final Map<String, Path> jars = new HashMap<>();

    private ClassFiles() {}

    static ClassFiles of(final ProgramFiles files, final ClassTable classes) throws IOException {
        final Set<String> runtime = runtime(files.runtime());
        final ClassFiles found = new ClassFiles();
        for (final Path path : files.jars()) {
            try (ZipFile jar = new ZipFile(path.toFile())) {
                for (final ZipEntry entry : Collections.list(jar.entries())) {
                    if (entry.getName().endsWith(CLASS)) {
                        final String name = plain(entry.getName());
                        if (classes.has(name) && !runtime.contains(name)) {
                            found.jars.putIfAbsent(name, path);
                        }
                    }
                }
            }
        }
        return found;
    }

    private static Set<String> runtime(final Path folder) throws IOException {
        final Set<String> names = new HashSet<>();
        try (FileSystem image = FileSystems.newFileSystem(URI.create("jrt:/"), Map.of("java.home", folder.toString()));
                Stream<Path> files = Files.walk(image.getPath("/modules"))) {
            files.filter(one -> one.toString().endsWith(CLASS))
                    .forEach(one ->
                            names.add(plain(one.subpath(2, one.getNameCount()).toString())));
        }
        return names;
    }

    private static String plain(final String file) {
        return Latin.of(file.substring(0, file.length() - CLASS.length()));
    }

    Optional<ClassModel> read(final String name) {
        final Path path = this.jars.get(name);
        if (path == null) {
            return Optional.empty();
        }
        try (ZipFile jar = new ZipFile(path.toFile())) {
            final ZipEntry entry = jar.getEntry(
                    new String(name.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8) + CLASS);
            try (InputStream in = jar.getInputStream(entry)) {
                return Optional.of(ClassFile.of().parse(in.readAllBytes()));
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The signature of a class with the types its class above was given; an empty text if it has none. */
    String signature(final String name) {
        return this.read(name)
                .flatMap(type -> type.findAttribute(Attributes.signature()))
                .map(one -> Latin.of(one.signature().stringValue()))
                .orElse("");
    }
}
