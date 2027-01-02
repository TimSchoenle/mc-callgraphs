package de.timscho.mccallgraphs.solve;

import java.lang.module.ModuleDescriptor;
import java.util.Set;
import java.util.stream.Collectors;
import pascal.taie.language.classes.JClass;

/**
 * The packages of the modules of the analysed JDK image, read from the image's own module descriptors
 * ({@link AnalysedJdk}), which tell the classes of the JDK's modules from every other class by their origin,
 * not by a package prefix (option {@code jdk-caller-by-origin}, {@link CallGraphRun#JDK_CALLER_BY_ORIGIN_OPTION}).
 *
 * <p>The analysed JDK is the image of {@link AnalysedJdk}, which the run also hands Tai-e and which
 * {@link CallGraphKey} keys by its {@code lib/modules}. The JVM defines every class of a package of a module of its image through that module, never
 * from the class path, so a class is the JDK's exactly when its package is one of those modules' packages. (The
 * image's directory index {@code jrt:/packages} is no such list: it also names directories that hold no package of a
 * module, such as {@code com} and {@code com.sun}.)
 */
final class JdkImagePackages {

    private final Set<String> packages;

    private JdkImagePackages(final Set<String> packages) {
        this.packages = packages;
    }

    /** Reads the packages of the modules of the analysed JDK's image. */
    static JdkImagePackages read() {
        return new JdkImagePackages(AnalysedJdk.image().moduleDescriptors().stream()
                .map(ModuleDescriptor::packages)
                .flatMap(Set::stream)
                .collect(Collectors.toUnmodifiableSet()));
    }

    /** Whether a class comes from the image: its package is a package of a module of the image. */
    boolean holds(final JClass type) {
        return this.holds(type.getName());
    }

    /** Whether a class, by its binary name, comes from the image. */
    boolean holds(final String className) {
        final int dot = className.lastIndexOf('.');
        return dot > 0 && this.packages.contains(className.substring(0, dot));
    }
}
