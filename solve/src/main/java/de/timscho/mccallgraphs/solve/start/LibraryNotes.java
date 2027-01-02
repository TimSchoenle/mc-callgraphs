package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The notes about the libraries of one run: a copy of those in the repository, and for each library nobody has read a
 * note this program writes.
 *
 * <p>Such a note holds the library's checksum and names every method in it that can run another one by reflection and
 * every native one. It says what is there and judges nothing. The analysis runs with it, but a check of the finished run
 * is red until somebody has read the library and put a note of their own into the repository.
 */
final class LibraryNotes {

    /** The file with the checksum of a whole library. */
    static final String WHOLE = "mixer.pin";

    /** The start of a line that names an option which rests on the file. */
    static final String ACCEPTED = "#! accepted ";

    /** The words in a note that the program wrote. */
    static final String UNREAD = "nobody has read this library";

    private static final String CLASS = ".class";
    private static final String MODULE = "module-info.class";

    private static final Map<String, Set<String>> RUNS_OTHERS = Map.of(
            "java/lang/reflect/Method", Set.of("invoke"),
            "java/lang/reflect/Constructor", Set.of("newInstance"),
            "java/lang/Class", Set.of("newInstance"),
            "java/lang/invoke/MethodHandle", Set.of("invoke", "invokeExact", "invokeWithArguments"),
            "java/lang/reflect/Proxy", Set.of("newProxyInstance"),
            "sun/misc/Unsafe", Set.of("allocateInstance"));

    private LibraryNotes() {}

    /**
     * A library as the analysis reads it.
     *
     * @param library the library
     * @param view the jar that is read
     * @param checksum the checksum of that jar
     * @param classes the checksum of each class in it, by its name with slashes
     */
    record Seen(Library library, Path view, String checksum, Map<String, String> classes) {

        static Seen of(final Library library, final Path folder) throws IOException {
            final Path view = RunAccess.view(library.jar(), folder);
            final Map<String, String> classes = new HashMap<>();
            try (ZipFile zip = new ZipFile(view.toFile())) {
                for (final ZipEntry entry : classEntries(zip)) {
                    final String name = entry.getName();
                    try (InputStream in = zip.getInputStream(entry)) {
                        classes.put(name.substring(0, name.length() - CLASS.length()), Digests.of(in));
                    }
                }
            }
            return new Seen(library, view, Digests.of(view), Map.copyOf(classes));
        }
    }

    /** Copies a folder with everything in it. */
    static void copy(final Path from, final Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (final Path source : walk.toList()) {
                final Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target);
                }
            }
        }
    }

    /**
     * Writes the missing notes.
     *
     * @param notes the run's copy of the notes
     * @param libraries the libraries of the run
     * @return the names of the libraries that got one
     */
    static List<String> complete(final Path notes, final List<Seen> libraries) throws IOException {
        final List<String> written = new ArrayList<>();
        for (final Seen seen : libraries) {
            final Path file = notes.resolve(seen.library().file()).resolve(WHOLE);
            if (seen.classes().isEmpty() || Files.exists(file)) {
                continue;
            }
            final Set<String> found = remarks(seen.view());
            final List<String> lines = new ArrayList<>();
            lines.add("# SHA-256 of the jar as the run reads it, written by the program that started the run.");
            lines.add("# " + seen.library().coordinate() + ": " + UNREAD + ". What it does by reflection or"
                    + " in native code is named here and not judged.");
            lines.addAll(found);
            lines.add(ACCEPTED + "reflection-client-jars no-foreign-reflection");
            lines.add(seen.checksum());
            Files.createDirectories(notes.resolve(seen.library().file()));
            Table.write(file, lines);
            written.add(seen.library().file());
        }
        return List.copyOf(written);
    }

    /**
     * The libraries that have a note of the program only, also where such a note stands in the repository.
     *
     * @param notes the run's copy of the notes, complete
     * @param libraries the libraries of the run
     * @return their names
     */
    static List<String> unread(final Path notes, final List<Seen> libraries) throws IOException {
        final List<String> unread = new ArrayList<>();
        for (final Seen seen : libraries) {
            final Path file = notes.resolve(seen.library().file()).resolve(WHOLE);
            if (!seen.classes().isEmpty() && Files.readString(file).contains(UNREAD)) {
                unread.add(seen.library().file());
            }
        }
        return List.copyOf(unread);
    }

    private static Set<String> remarks(final Path jar) throws IOException {
        final Set<String> found = new TreeSet<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (final ZipEntry entry : classEntries(zip)) {
                try (InputStream in = zip.getInputStream(entry)) {
                    remarks(ClassFile.of().parse(in.readAllBytes()), found);
                }
            }
        }
        return found;
    }

    private static void remarks(final ClassModel type, final Set<String> found) {
        for (final MethodModel method : type.methods()) {
            final String name = type.thisClass().asInternalName() + "#"
                    + method.methodName().stringValue() + method.methodType().stringValue();
            if (method.flags().has(AccessFlag.NATIVE)) {
                found.add("# native " + name);
            }
            method.code()
                    .ifPresent(code -> code.forEach(element -> {
                        if (element instanceof final InvokeInstruction call) {
                            final String owner = call.owner().asInternalName();
                            final String called = call.name().stringValue();
                            if (RUNS_OTHERS.getOrDefault(owner, Set.of()).contains(called)) {
                                found.add("# reflection " + name + " " + owner + "#" + called);
                            }
                        }
                    }));
        }
    }

    private static List<ZipEntry> classEntries(final ZipFile zip) {
        final List<ZipEntry> entries = new ArrayList<>();
        zip.stream()
                .filter(entry ->
                        entry.getName().endsWith(CLASS) && !entry.getName().endsWith(MODULE))
                .forEach(entries::add);
        return entries;
    }
}
