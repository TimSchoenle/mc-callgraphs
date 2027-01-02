package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Option {@code varhandle-references-linkage-only} ({@link CallGraphRun#VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION}) of
 * {@link VarHandlePlugin}'s deferral of the coarse {@code Unsafe} accesses inside encapsulated JDK members: a reflective
 * call edge ({@code Method#invoke}) into an access method of
 * {@code java.lang.invoke.VarHandleReferences$FieldInstanceReadOnly}, {@code $FieldInstanceReadWrite},
 * {@code $FieldStaticReadOnly}, {@code $FieldStaticReadWrite} or {@code $Array} turns none of its deferred accesses
 * active, and a JDK call of {@code setAccessible} that such a member's {@code Method} reached does not either. The edge
 * stays in the call graph and the member's body is analysed; only its deferred coarse accesses stay off. Every other
 * call edge, and the member's being an entry, still turns them active, Tai-e's {@code invokedynamic} edges included:
 * their handle may come from a lookup made in another class than the site's, so the edge does not tell whether the
 * lookup lay outside {@code java.lang.invoke}, which the premise needs (conservative; none reached such a member in the
 * gates).
 *
 * <p>Premise varhandle-linkage-only: "No code calls the access methods of java.lang.invoke.VarHandleReferences$FieldInstanceReadOnly,
 * $FieldInstanceReadWrite, $FieldStaticReadOnly, $FieldStaticReadWrite or $Array by core reflection (Method.invoke) or
 * through a MethodHandle from a lookup outside java.lang.invoke; they run only through the JVM's VarHandle linkage
 * (VarForm member names invoked by linkToStatic), which the analysis models at the VarHandle call site."
 *
 * <p>The option stands down (behaves as unset, with a log line) unless its pins hold in the analysed world
 * ({@link #standDownReason}): each of the five classes is present, lies in {@code java.lang.invoke} and is neither
 * public nor protected, and so is each of its access methods; the module descriptor of the analysed JDK's
 * {@code java.base} is not open and opens no package; and no class file outside {@code java.lang.invoke} of the JDK
 * image, and no class file of the client or library jars, holds the text {@code VarHandleReferences} (a class constant,
 * a string or a descriptor naming one of the classes). An access method is a static method whose first parameter is a
 * {@code java.lang.invoke.VarHandle}: the shape of the members a {@code VarForm} names, which the JVM's linkage passes
 * the handle first; each class must have one, else the shape changed and the option stands down. The JDK read is the
 * one the analysis runs on, which is the analysed one ({@link JdkImagePackages}). The descriptor pin does not see a
 * command line {@code --add-opens} or a manifest {@code Add-Opens}; the premise covers those.
 */
final class VarHandleReferencesDoor {

    /** The package of the classes, with its trailing dot. */
    static final String PACKAGE = "java.lang.invoke.";

    /** The outer class whose nested classes hold the access methods. */
    private static final String OUTER = PACKAGE + "VarHandleReferences";

    /** The simple text every class file naming one of the classes holds (a class constant, string or descriptor). */
    private static final byte[] NAME = "VarHandleReferences".getBytes(StandardCharsets.US_ASCII);

    /** The five classes whose access methods the premise names. */
    static final List<String> CLASSES = List.of(
            OUTER + "$FieldInstanceReadOnly",
            OUTER + "$FieldInstanceReadWrite",
            OUTER + "$FieldStaticReadOnly",
            OUTER + "$FieldStaticReadWrite",
            OUTER + "$Array");

    private static final String VAR_HANDLE = PACKAGE + "VarHandle";
    private static final String REFLECTIVE_EDGE = "pascal.taie.analysis.pta.plugin.reflection.ReflectiveCallEdge";
    private static final String REFLECT_METHOD = "java.lang.reflect.Method";
    private static final String INVOKE = "invoke";
    private static final String CLASS_SUFFIX = ".class";

    /** The directory of the exempt package in the JDK image's {@code java.base}. */
    private static final String JDK_EXEMPT = "/modules/java.base/java/lang/invoke/";

    private VarHandleReferencesDoor() {}

    /** Whether a method is an access method of one of the five classes: static, with a {@code VarHandle} first. */
    static boolean isAccessMethod(final JMethod method) {
        return method.isStatic()
                && method.getParamCount() > 0
                && method.getParamType(0).getName().equals(VAR_HANDLE)
                && CLASSES.contains(method.getDeclaringClass().getName());
    }

    /**
     * Whether a call edge is one the premise rules out for an access method, from any caller: a reflective edge of
     * Tai-e's reflection model ({@code ReflectiveCallEdge}, by class name, as the plugin reads it elsewhere) from a
     * call of {@code Method#invoke}.
     */
    static boolean isReflectiveInvoke(final Edge<CSCallSite, CSMethod> edge) {
        return edge.getClass().getName().equals(REFLECTIVE_EDGE)
                && isMethodInvoke(edge.getCallSite().getCallSite());
    }

    /** Whether a call site calls {@code java.lang.reflect.Method#invoke}. */
    static boolean isMethodInvoke(final Invoke site) {
        return !site.isDynamic()
                && site.getMethodRef().getName().equals(INVOKE)
                && site.getMethodRef().getDeclaringClass().getName().equals(REFLECT_METHOD);
    }

    /**
     * Why the option stands down in the analysed world, or empty when every pin holds: the modifiers of the classes and
     * their access methods in the hierarchy ({@link #modifierMismatch}), the analysed JDK's {@code java.base}
     * descriptor ({@link #openMismatch}) and the class files of the JDK image and of the jars ({@link #namingClass}).
     */
    static Optional<String> standDownReason(final ClassHierarchy hierarchy, final List<String> classPath) {
        final String modifiers = modifierMismatch(hierarchy);
        if (modifiers != null) {
            return Optional.of(modifiers);
        }
        final Optional<ModuleDescriptor> base = AnalysedJdk.image().moduleDescriptors().stream()
                .filter(module -> module.name().equals("java.base"))
                .findFirst();
        if (base.isEmpty()) {
            return Optional.of("the analysed JDK has no module java.base");
        }
        final String opens = openMismatch(base.get());
        if (opens != null) {
            return Optional.of(opens);
        }
        try {
            final String naming = namingClass(classPath);
            return naming == null
                    ? Optional.empty()
                    : Optional.of("the class file " + naming + " outside java.lang.invoke names VarHandleReferences");
        } catch (final IOException | InvalidPathException e) {
            return Optional.of("the class files cannot be read: " + e);
        }
    }

    /**
     * Why the classes or their access methods break the modifier pin, or null: each class is in the hierarchy, neither
     * public nor protected, and declares at least one access method ({@link #isAccessMethod}), none public or protected.
     */
    static @Nullable String modifierMismatch(final ClassHierarchy hierarchy) {
        for (final String name : CLASSES) {
            final JClass type = hierarchy.getClass(name);
            if (type == null) {
                return "the class " + name + " is not in the analysed world";
            }
            if (type.isPublic() || type.isProtected()) {
                return "the class " + name + " is public or protected";
            }
            final String methods = accessMethodMismatch(type);
            if (methods != null) {
                return methods;
            }
        }
        return null;
    }

    /** Why a class's access methods break the modifier pin, or null: it has one, and none is public or protected. */
    private static @Nullable String accessMethodMismatch(final JClass type) {
        int found = 0;
        for (final JMethod method : type.getDeclaredMethods()) {
            if (isAccessMethod(method)) {
                if (method.isPublic() || method.isProtected()) {
                    return "the access method " + method.getSignature() + " is public or protected";
                }
                found++;
            }
        }
        return found == 0 ? "the class " + type.getName() + " has no access method" : null;
    }

    /** Why a module descriptor breaks the pin that {@code java.base} opens nothing, or null. */
    static @Nullable String openMismatch(final ModuleDescriptor descriptor) {
        if (descriptor.isOpen()) {
            return "the module " + descriptor.name() + " is open";
        }
        if (!descriptor.opens().isEmpty()) {
            return "the module " + descriptor.name() + " opens " + descriptor.opens();
        }
        return null;
    }

    /**
     * The first class file that names the classes, or null: a class file of the analysed JDK image outside
     * {@code java.base}'s {@code java/lang/invoke}, or any class file of a jar or directory of the class path (a class
     * of a jar in {@code java.lang.invoke} is never exempt: the JVM defines no {@code java.} class from a jar).
     */
    static @Nullable String namingClass(final List<String> classPath) throws IOException {
        for (final String entry : classPath) {
            final String naming = namingClassIn(Path.of(entry));
            if (naming != null) {
                return naming;
            }
        }
        return namingJdkClass();
    }

    /** The first class file of a jar or directory that names the classes, or null. */
    static @Nullable String namingClassIn(final Path entry) throws IOException {
        if (Files.isDirectory(entry)) {
            return namingClassInTree(entry, "", "");
        }
        try (JarFile jar = new JarFile(entry.toFile(), false)) {
            final Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                final JarEntry one = entries.nextElement();
                if (!one.isDirectory() && one.getName().endsWith(CLASS_SUFFIX)) {
                    try (InputStream in = jar.getInputStream(one)) {
                        if (names(in.readAllBytes())) {
                            return entry + "!/" + one.getName();
                        }
                    }
                }
            }
        }
        return null;
    }

    /** The first class file of the analysed JDK image outside its exempt package that names the classes, or null. */
    private static @Nullable String namingJdkClass() throws IOException {
        return namingClassInTree(AnalysedJdk.image().getPath("/modules"), "jrt:", JDK_EXEMPT);
    }

    /** The first class file under a root, outside an exempt directory (none when empty), that names the classes. */
    private static @Nullable String namingClassInTree(final Path root, final String label, final String exempt)
            throws IOException {
        final List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(final Path directory, final BasicFileAttributes attributes) {
                return !exempt.isEmpty() && (slashed(directory) + "/").equals(exempt)
                        ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(final Path file, final BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && slashed(file).endsWith(CLASS_SUFFIX)) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        for (final Path file : files) {
            if (names(Files.readAllBytes(file))) {
                return label + file;
            }
        }
        return null;
    }

    private static String slashed(final Path path) {
        return path.toString().replace('\\', '/');
    }

    /** Whether class file bytes hold the text {@code VarHandleReferences} (UTF-8 constants hold ASCII as is). */
    static boolean names(final byte[] classFile) {
        final int last = classFile.length - NAME.length;
        for (int start = 0; start <= last; start++) {
            int matched = 0;
            while (matched < NAME.length && classFile[start + matched] == NAME[matched]) {
                matched++;
            }
            if (matched == NAME.length) {
                return true;
            }
        }
        return false;
    }
}
