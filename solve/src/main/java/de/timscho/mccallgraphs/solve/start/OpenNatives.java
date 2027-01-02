package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.InvokeDynamicEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The native methods that may get an object of the game without a rule of the analysis that covers it.
 *
 * <p>Native code can call any method of an object it gets. If the declared type of a parameter is an interface or an abstract
 * class, the analysis has a rule for it. For a class that can be extended, for {@code Object} and for an array it has none.
 * Such a method is harmless if no object of the game can arrive there, or if its native code calls nothing of it. The first
 * is decided here from the class files. The second needs somebody who reads the source of the library, and stands in a table
 * beside the note about exactly that jar.
 */
final class OpenNatives {

    /** The table of a library with the native methods whose source was read: the method, and where its source is. */
    static final String READ = "natives-read.tsv";

    /** Why such a method is harmless, or that nobody knows. */
    enum Reason {
        TYPE("no class of the game is below the type"),
        NOT_NAMED("no code of the release names the method"),
        CALLBACK("the analysis has its callback"),
        SOURCE("its source was read"),
        UNREAD("nobody has read its source");

        private final String words;

        Reason(final String words) {
            this.words = words;
        }

        String words() {
            return this.words;
        }
    }

    /** What is known of a class without loading it. */
    private record Type(int flags, List<String> above) {}

    /** A native method of a jar, and the classes its parameters are or hold. */
    private record Native(String jar, String owner, String signature, List<ClassDesc> parameters) {

        String key() {
            return this.owner + "#" + this.signature;
        }
    }

    private final Map<String, Type> types = new HashMap<>();
    private final List<Native> natives = new ArrayList<>();
    private final Set<String> ofTheGame = new HashSet<>();
    private final Set<String> named = new HashSet<>();

    private OpenNatives() {}

    /**
     * Finds them.
     *
     * @param program the program of the game
     * @param libraries the libraries of the run
     * @param notes the run's copy of the notes
     * @param callbacks the native methods whose callbacks the analysis has in its table
     * @return each method by its class, name and descriptor
     */
    static SortedMap<String, Reason> of(
            final Path program, final List<LibraryNotes.Seen> libraries, final Path notes, final Set<String> callbacks)
            throws IOException {
        final OpenNatives search = new OpenNatives();
        final Map<String, Path> jars = new TreeMap<>();
        libraries.forEach(library -> jars.put(library.library().file(), library.view()));
        // One jar after the other and names only: all classes at once do not fit into the memory of this program.
        final List<String> ofTheProgram = search.look("", program);
        for (final Map.Entry<String, Path> jar : jars.entrySet()) {
            search.look(jar.getKey(), jar.getValue());
        }
        search.climb(ofTheProgram);
        search.natives.removeIf(one -> search.open(one).isEmpty());
        final Set<String> wanted =
                search.natives.stream().map(Native::signature).collect(Collectors.toSet());
        search.names(program, wanted);
        for (final Path jar : jars.values()) {
            search.names(jar, wanted);
        }
        final SortedMap<String, Reason> found = new TreeMap<>();
        for (final Native one : search.natives) {
            final Set<String> read = read(notes.resolve(one.jar()).resolve(READ));
            found.merge(
                    one.key(),
                    search.reason(one, callbacks, read),
                    (first, second) -> first.compareTo(second) > 0 ? first : second);
        }
        return found;
    }

    /** One line for each method, for the folder of the run. */
    static List<String> lines(final SortedMap<String, Reason> found) {
        return found.entrySet().stream()
                .map(one -> one.getValue().words() + "\t" + one.getKey())
                .sorted()
                .toList();
    }

    /** How many there are for each reason, without a name. */
    static String said(final SortedMap<String, Reason> found) {
        final List<String> counts = new ArrayList<>();
        for (final Reason reason : Reason.values()) {
            final long count = found.values().stream().filter(reason::equals).count();
            counts.add(reason.words() + " " + count);
        }
        return String.join(", ", counts);
    }

    private static Set<String> read(final Path table) throws IOException {
        final Set<String> methods = new HashSet<>();
        if (Files.isRegularFile(table)) {
            for (final String line : Table.lines(table)) {
                final List<String> row = List.of(line.split("\t", -1));
                // A row without the place of the source is no reading.
                if (row.size() == 2 && !row.getLast().isBlank()) {
                    methods.add(row.getFirst());
                }
            }
        }
        return methods;
    }

    private Reason reason(final Native method, final Set<String> callbacks, final Set<String> read) {
        if (this.open(method).stream().noneMatch(this.ofTheGame::contains)) {
            return Reason.TYPE;
        }
        if (!this.named.contains(method.signature())) {
            return Reason.NOT_NAMED;
        }
        if (callbacks.contains(method.key())) {
            return Reason.CALLBACK;
        }
        return read.contains(method.key()) ? Reason.SOURCE : Reason.UNREAD;
    }

    /**
     * Notes the classes and the native methods of a jar.
     *
     * @return its classes, and the types of what Java makes for its lambda expressions
     */
    private List<String> look(final String jar, final Path file) throws IOException {
        final List<String> held = new ArrayList<>();
        for (final ClassModel type : ProgramClasses.of(file)) {
            final String name = type.thisClass().asInternalName();
            final List<String> above = new ArrayList<>();
            type.superclass().map(ClassEntry::asInternalName).ifPresent(above::add);
            type.interfaces().stream().map(ClassEntry::asInternalName).forEach(above::add);
            this.types.putIfAbsent(name, new Type(type.flags().flagsMask(), List.copyOf(above)));
            held.add(name);
            for (final PoolEntry entry : type.constantPool()) {
                if (entry instanceof final InvokeDynamicEntry made) {
                    name(made.typeSymbol().returnType()).ifPresent(held::add);
                }
            }
            for (final MethodModel method : type.methods()) {
                if (method.flags().has(AccessFlag.NATIVE)) {
                    this.natives.add(new Native(
                            jar,
                            name,
                            method.methodName().stringValue()
                                    + method.methodType().stringValue(),
                            method.methodTypeSymbol().parameterList()));
                }
            }
        }
        return held;
    }

    /** Notes which of the methods the code of a jar names. */
    private void names(final Path file, final Set<String> wanted) throws IOException {
        for (final ClassModel type : ProgramClasses.of(file)) {
            for (final PoolEntry entry : type.constantPool()) {
                if (entry instanceof final MemberRefEntry member) {
                    final String signature =
                            member.name().stringValue() + member.type().stringValue();
                    if (wanted.contains(signature)) {
                        this.named.add(signature);
                    }
                }
            }
        }
    }

    /** Everything above the classes of the game. */
    private void climb(final List<String> program) {
        final Deque<String> waiting = new ArrayDeque<>(program);
        while (!waiting.isEmpty()) {
            final String name = waiting.remove();
            if (this.ofTheGame.add(name)) {
                waiting.addAll(this.type(name).above());
            }
        }
    }

    /** The types of the parameters that no rule of the analysis covers. */
    private List<String> open(final Native method) {
        return method.parameters().stream()
                .filter(this::isOpen)
                .flatMap(parameter -> name(parameter).stream())
                .toList();
    }

    private boolean isOpen(final ClassDesc parameter) {
        return name(parameter)
                .map(name -> this.type(name).flags())
                .filter(flags -> !Modifier.isFinal(flags))
                .filter(flags -> parameter.isArray() || !(Modifier.isInterface(flags) || Modifier.isAbstract(flags)))
                .isPresent();
    }

    /** The name of a class, or of what an array holds in the end; none for a number. */
    private static Optional<String> name(final ClassDesc type) {
        ClassDesc held = type;
        while (held.isArray()) {
            held = held.componentType();
        }
        final String descriptor = held.descriptorString();
        return held.isPrimitive() ? Optional.empty() : Optional.of(descriptor.substring(1, descriptor.length() - 1));
    }

    private Type type(final String name) {
        return this.types.computeIfAbsent(name, OpenNatives::ofJava);
    }

    /** A class of Java. One that is nowhere counts as open and has nothing above it. */
    private static Type ofJava(final String name) {
        try {
            final Class<?> type = Class.forName(name.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
            final List<String> above = Stream.concat(
                            Optional.ofNullable(type.getSuperclass()).stream(), Arrays.stream(type.getInterfaces()))
                    .map(one -> one.getName().replace('.', '/'))
                    .toList();
            return new Type(type.getModifiers(), above);
        } catch (final ClassNotFoundException e) {
            return new Type(0, List.of());
        }
    }
}
