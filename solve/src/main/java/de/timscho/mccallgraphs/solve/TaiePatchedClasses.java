package de.timscho.mccallgraphs.solve;

import java.security.CodeSource;
import java.util.List;

/**
 * The Soot and FlowDroid classes the Tai-e fork patches. Its jar carries them in place of the classes of the same name
 * in the stock Soot and FlowDroid jars, which are on the class path too: the class loader takes the first jar that
 * holds a class, so the analysis runs Tai-e's patched classes only while Tai-e's jar comes first.
 */
final class TaiePatchedClasses {

    /** The patched classes (the entries of the fork's {@code lib/*-modified.jar}), by binary name. */
    static final List<String> NAMES = List.of(
            "soot.Main",
            "soot.PackManager",
            "soot.JastAddJ.Program",
            "soot.JastAddJ.Program$1",
            "soot.JastAddJ.Stmt",
            "soot.JastAddJ.VarAccess",
            "soot.jimple.infoflow.android.resources.LayoutFileParser",
            "soot.jimple.infoflow.android.resources.LayoutFileParser$1");

    /** A class of Tai-e's own, which only Tai-e's jar holds. */
    private static final String TAIE_CLASS = "pascal.taie.Main";

    private TaiePatchedClasses() {}

    /**
     * Checks that the loader loads every patched class from the jar Tai-e's own classes come from.
     *
     * @param loader the class loader of the analysis
     * @throws IllegalStateException if a patched class is missing or loads from another jar
     */
    static void verify(final ClassLoader loader) {
        final String taie = location(loader, TAIE_CLASS);
        for (final String name : NAMES) {
            final String from = location(loader, name);
            if (!from.equals(taie)) {
                throw new IllegalStateException(name + " loads from " + from + ", not from Tai-e's jar " + taie
                        + ": the stock class wins; put Tai-e's jar before the Soot and FlowDroid jars");
            }
        }
    }

    /** The class path entry the loader loads the class from, without initialising it. */
    private static String location(final ClassLoader loader, final String name) {
        final Class<?> type;
        try {
            type = Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(name + " is not on the analysis's class path", e);
        }
        final CodeSource source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IllegalStateException(name + " has no code source");
        }
        return source.getLocation().toExternalForm();
    }
}
