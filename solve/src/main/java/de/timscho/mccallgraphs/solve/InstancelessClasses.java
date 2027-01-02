package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import pascal.taie.config.JdkImage;

/**
 * The client classes the accepted premises leave without an instance, derived from the class files of a client and its
 * libraries:
 *
 * <ul>
 *   <li>the server getter's return type and its subclasses: no server object exists in the session
 *       ({@link NoServerPlugin});
 *   <li>a proper subclass of the client-side getter's owner whose every constructor makes the getter answer false
 *       ({@link ClientSideFlag}): every level the client analyses is client-side ({@link ClientSideFold}). An object
 *       created without a constructor holds the flag's default, false, too.
 *   <li>a client class the profile names and its subclasses ({@link CallGraphRun#INSTANCELESS_TYPES_OPTION}): the
 *       profile states the premise that no object of it exists.
 * </ul>
 *
 * <p>Not taken: the second half of the premise of {@link ServerSideClasses}, that the client passes no null for a
 * server argument (the client's commands do). Left out because an instance could exist or the subtypes are not known:
 * an interface, a {@code Throwable}, and, for the second rule, a class with a subclass that is {@code Serializable}
 * (the flag could come from a stream) or has an ancestor without a class file. A library class that extends a class of
 * either hierarchy refuses the derivation, as it could override the getter.
 */
final class InstancelessClasses {

    private static final String CLASS_SUFFIX = ".class";
    private static final String THROWABLE = "java/lang/Throwable";
    private static final String SERIALIZABLE = "java/io/Serializable";

    /** The supertypes of a class, superclass first. */
    private record Header(@Nullable String superName, List<String> interfaces) {}

    private final Map<String, ClassReader> client = new TreeMap<>();
    private final Map<String, Header> headers = new HashMap<>();
    private final Set<String> libraries = new HashSet<>();

    private InstancelessClasses() {}

    /**
     * Derives the classes without an instance.
     *
     * @param jar the client jar
     * @param libraryJars the client's library jars
     * @param clientSideGetter the client-side getter, as a method key {@code owner#name()Z}
     * @param serverGetter the server getter, as a method key that returns the server class
     * @param types the internal names of the classes the profile states to have no instance
     * @return the internal names of the classes
     * @throws IllegalArgumentException if a getter is no method key
     * @throws IllegalStateException if a getter's class is not one of the client's, the client-side getter does not
     *     just return a private final field its owner's constructors alone write, every class of its owner would be
     *     without an instance, a library class extends a class of one of the hierarchies, or a named type is no class
     *     of the client or a {@code Throwable}
     * @throws IOException if a jar cannot be read
     */
    static NavigableSet<String> of(
            final Path jar,
            final List<Path> libraryJars,
            final String clientSideGetter,
            final String serverGetter,
            final List<String> types)
            throws IOException {
        final InstancelessClasses classes = new InstancelessClasses();
        classes.readClient(jar);
        for (final Path library : libraryJars) {
            classes.readLibrary(library);
        }
        final NavigableSet<String> result = classes.serverClasses(serverGetter);
        result.addAll(classes.levelClasses(clientSideGetter));
        for (final String type : types) {
            result.addAll(classes.namedClasses(type));
        }
        return Collections.unmodifiableNavigableSet(result);
    }

    private void readClient(final Path jar) throws IOException {
        forEachClass(jar, reader -> {
            this.client.put(reader.getClassName(), reader);
            this.headers.put(reader.getClassName(), new Header(reader.getSuperName(), List.of(reader.getInterfaces())));
        });
    }

    private void readLibrary(final Path jar) throws IOException {
        forEachClass(jar, reader -> {
            this.libraries.add(reader.getClassName());
            this.headers.putIfAbsent(
                    reader.getClassName(), new Header(reader.getSuperName(), List.of(reader.getInterfaces())));
        });
    }

    /** Receives the class files of a jar. */
    @FunctionalInterface
    private interface ClassSink {
        void accept(ClassReader reader) throws IOException;
    }

    private static void forEachClass(final Path jar, final ClassSink sink) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            final Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                if (entry.getName().endsWith(CLASS_SUFFIX) && !entry.getName().endsWith("module-info.class")) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        sink.accept(new ClassReader(in.readAllBytes()));
                    }
                }
            }
        }
    }

    /** The server class and its subclasses. */
    private NavigableSet<String> serverClasses(final String getter) {
        final int open = getter.indexOf('(');
        final Type server = open < 0 ? Type.VOID_TYPE : Type.getReturnType(getter.substring(open));
        if (server.getSort() != Type.OBJECT) {
            throw new IllegalArgumentException("not a method key of a getter that returns a class: " + getter);
        }
        final NavigableSet<String> result = new TreeSet<>();
        for (final String type : this.hierarchy(server.getInternalName(), "server getter")) {
            if (!this.ancestors(type).contains(THROWABLE)) {
                result.add(type);
            }
        }
        return result;
    }

    /** The subclasses of the client-side getter's owner whose flag is false in every instance. */
    private NavigableSet<String> levelClasses(final String getter) {
        final int hash = getter.indexOf('#');
        final String owner = hash < 0 ? getter : getter.substring(0, hash);
        final NavigableSet<String> levels = this.hierarchy(owner, "client-side getter");
        final Map<String, ClassNode> nodes = new HashMap<>();
        levels.forEach(type -> nodes.put(type, this.node(type)));
        final ClientSideFlag flag = new ClientSideFlag(nodes, owner, getter.substring(hash + 1));
        if (levels.stream().anyMatch(type -> !type.equals(owner) && this.overrides(type, getter, hash))) {
            throw new IllegalStateException("a subclass overrides the client-side getter " + getter);
        }
        if (flag.isAlwaysFalse(owner)) {
            throw new IllegalStateException("every instance of " + owner + " answers false to " + getter
                    + ", so no level at all would be client-side");
        }
        final NavigableSet<String> result = new TreeSet<>();
        for (final String type : levels) {
            if (flag.isAlwaysFalse(type) && this.subclasses(type).stream().allMatch(this::isDecidable)) {
                result.add(type);
            }
        }
        return result;
    }

    /** A class the profile names and its subclasses. */
    private NavigableSet<String> namedClasses(final String type) {
        final NavigableSet<String> result = this.hierarchy(type, CallGraphRun.INSTANCELESS_TYPES_OPTION);
        if (this.ancestors(type).contains(THROWABLE)) {
            throw new IllegalStateException("the class " + type + " of the " + CallGraphRun.INSTANCELESS_TYPES_OPTION
                    + " is a Throwable, which the virtual machine can create");
        }
        return result;
    }

    private boolean overrides(final String type, final String getter, final int hash) {
        for (final MethodNode method : this.node(type).methods) {
            if ((method.name + method.desc).equals(getter.substring(hash + 1))) {
                return true;
            }
        }
        return false;
    }

    /** Whether every ancestor of a class is known and none lets an instance exist that no constructor made. */
    private boolean isDecidable(final String type) {
        final Set<String> ancestors = this.ancestors(type);
        return !ancestors.contains(THROWABLE)
                && !ancestors.contains(SERIALIZABLE)
                && ancestors.stream().allMatch(ancestor -> this.header(ancestor) != null);
    }

    /** A client class and its subclasses in the client; fails if it is none, or a library class extends one of them. */
    private NavigableSet<String> hierarchy(final String owner, final String what) {
        final ClassReader declared = this.client.get(owner);
        if (declared == null || (declared.getAccess() & Opcodes.ACC_INTERFACE) != 0) {
            throw new IllegalStateException("the client declares no class " + owner + " of the " + what);
        }
        for (final String library : this.libraries) {
            if (!this.client.containsKey(library) && this.superclasses(library).contains(owner)) {
                throw new IllegalStateException(
                        "the library class " + library + " extends " + owner + " of the " + what);
            }
        }
        return this.subclasses(owner);
    }

    /** A class and its subclasses in the client. */
    private NavigableSet<String> subclasses(final String owner) {
        final NavigableSet<String> result = new TreeSet<>();
        for (final String type : this.client.keySet()) {
            if (this.superclasses(type).contains(owner)) {
                result.add(type);
            }
        }
        return result;
    }

    private Set<String> superclasses(final String type) {
        final Set<String> chain = new HashSet<>();
        String current = type;
        while (current != null && chain.add(current)) {
            final Header header = this.header(current);
            current = header == null ? null : header.superName();
        }
        return chain;
    }

    /** A class and all its superclasses and superinterfaces. */
    private Set<String> ancestors(final String type) {
        final Set<String> result = new HashSet<>();
        this.addAncestors(type, result);
        return result;
    }

    private void addAncestors(final String type, final Set<String> result) {
        if (!result.add(type)) {
            return;
        }
        final Header header = this.header(type);
        if (header != null) {
            if (header.superName() != null) {
                this.addAncestors(header.superName(), result);
            }
            header.interfaces().forEach(parent -> this.addAncestors(parent, result));
        }
    }

    /** The supertypes of a class of the client, of a library or of the analysed JDK; null if it has none. */
    private @Nullable Header header(final String type) {
        final Header known = this.headers.get(type);
        if (known != null) {
            return known;
        }
        try {
            final byte[] file = jdkClassFile(type);
            if (file == null) {
                return null;
            }
            final ClassReader reader = new ClassReader(file);
            final Header read = new Header(reader.getSuperName(), List.of(reader.getInterfaces()));
            this.headers.put(type, read);
            return read;
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read the class file of " + type, e);
        }
    }

    /** The class file of a class of the analysed JDK, or null: its package names the module that holds it. */
    private static byte @Nullable [] jdkClassFile(final String type) throws IOException {
        final int slash = type.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        final JdkImage image = AnalysedJdk.image();
        final Path modules =
                image.getPath("/packages/" + type.substring(0, slash).replace('/', '.'));
        if (!Files.isDirectory(modules)) {
            return null;
        }
        try (DirectoryStream<Path> holders = Files.newDirectoryStream(modules)) {
            for (final Path module : holders) {
                final Path file = image.getPath("/modules/" + module.getFileName() + "/" + type + CLASS_SUFFIX);
                if (Files.isRegularFile(file)) {
                    return Files.readAllBytes(file);
                }
            }
        }
        return null;
    }

    private ClassNode node(final String type) {
        final ClassReader reader = this.client.get(type);
        if (reader == null) {
            throw new IllegalStateException("the client declares no class " + type);
        }
        final ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }
}
