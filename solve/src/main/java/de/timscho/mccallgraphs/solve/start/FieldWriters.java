package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Searches the program and its libraries for ways to write a private field of the Java runtime's annotation objects.
 * Nobody may do that under the premise {@code annotation-fields-own-stores}.
 *
 * <p>Java itself refuses reflection on these fields, as their module opens the package to nobody. So a way is
 *
 * <ul>
 *   <li>a class that opens a package of another module, or uses an agent;
 *   <li>a class with a text that names the class of these objects or its package;
 *   <li>a jar whose manifest opens a package or names an agent;
 *   <li>a start argument that does one of these.
 * </ul>
 *
 * <p>Memory offsets are another way, and not searched here: every place that asks for one names its fields, by constants or
 * in the table of offset uses, or the run is refused. Code outside the package cannot name the class of these objects by a
 * constant, as that class is not public. A test shows that no row of the table covers these fields.
 *
 * <p>Not seen: native code, and a name that is put together while the program runs.
 */
final class FieldWriters {

    /** The option that rests on the premise. */
    static final String OPTION = "reflection-annotation-equals-members";

    private static final String CLASS = ".class";
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final Set<String> OPENS = Set.of("addOpens", "implAddOpens", "implAddOpensToAllUnnamed");
    private static final String AGENT = "java/lang/instrument/Instrumentation";
    private static final List<String> NAMES =
            List.of("AnnotationInvocationHandler", "sun.reflect.annotation", "sun/reflect/annotation");
    private static final List<String> ATTRIBUTES = List.of("Add-Opens", "Agent-Class", "Premain-Class");
    private static final List<String> OPENING_ARGUMENTS =
            List.of("--add-opens", "--illegal-access", "--patch-module", "-javaagent", "-agentlib", "-agentpath");

    private FieldWriters() {}

    /**
     * The ways in some jars.
     *
     * @param jars the jars as the run reads them
     * @return the names of the classes, and of the jars whose manifest is a way
     */
    static List<String> inJars(final List<Path> jars) throws IOException {
        final Set<String> found = new TreeSet<>();
        for (final Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                for (final ZipEntry entry : zip.stream().toList()) {
                    if (entry.getName().endsWith(CLASS)) {
                        final ClassModel type = ClassFile.of().parse(content(zip, entry));
                        if (isWay(type)) {
                            found.add(type.thisClass().asInternalName());
                        }
                    } else if (entry.getName().equals(MANIFEST) && isWay(content(zip, entry))) {
                        found.add(jar.getFileName() + "!/" + MANIFEST);
                    }
                }
            }
        }
        return List.copyOf(found);
    }

    /** The arguments in a version file that open a module or load an agent. The example has no version file. */
    static List<String> inArguments(final Path versionFile) throws IOException {
        if (!Files.exists(versionFile)) {
            return List.of();
        }
        final String text = Files.readString(versionFile);
        return OPENING_ARGUMENTS.stream().filter(text::contains).toList();
    }

    /** All ways of a run. */
    static List<String> of(final List<Path> jars, final Path versionFile) throws IOException {
        final List<String> all = new ArrayList<>(inJars(jars));
        all.addAll(inArguments(versionFile));
        return List.copyOf(all);
    }

    private static byte[] content(final ZipFile zip, final ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private static boolean isWay(final byte[] manifest) {
        final String text = new String(manifest, StandardCharsets.UTF_8);
        return ATTRIBUTES.stream().anyMatch(text::contains);
    }

    private static boolean isWay(final ClassModel type) {
        for (final PoolEntry entry : type.constantPool()) {
            final boolean way = switch (entry) {
                case final StringEntry text -> NAMES.stream().anyMatch(text.stringValue()::contains);
                case final MemberRefEntry member -> isWay(member);
                default -> false;
            };
            if (way) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWay(final MemberRefEntry member) {
        final String owner = member.owner().asInternalName();
        return owner.equals(AGENT)
                || (owner.equals("java/lang/Module")
                        && OPENS.contains(member.name().stringValue()));
    }
}
