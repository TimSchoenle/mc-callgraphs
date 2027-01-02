package de.timscho.mccallgraphs.solve;

import java.util.List;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.language.classes.JClass;

/**
 * Restricts the analysed library code to named packages: a scope between the client's own code only ({@code
 * only-app:true}) and the full scope. The run's option {@code analysed-libraries:[prefix,...]} names internal name
 * prefixes ({@code java/lang/invoke/}); {@link CallGraphRun} takes that option out of Tai-e's options and runs this
 * plugin instead. Before the solve starts, every method of a library class (one outside the application class path)
 * whose internal name starts with none of the prefixes is an ignored method of the solver: as under {@code
 * only-app:true}, a call to it is an edge, but its body is never processed, so nothing flows through it. The dump
 * reads the same scope ({@link SolvedGraphDump.Run#processes}), so a call of such a method holds an unresolved
 * passage, as an unprocessed library body does under {@code only-app:true}.
 *
 * <p>The scope is a gate's, never the call graph's: what flows only through an ignored body is missed, which only the
 * full scope catches. The class hierarchy is complete when the solve starts (Tai-e builds the closed world first), so
 * every class the solve can reach is decided here.
 */
public final class LibraryScopePlugin implements Plugin {

    /** The run's option that names the analysed library prefixes; not one of Tai-e's. */
    static final String OPTION = "analysed-libraries";

    private @Nullable Solver solver;

    /** Creates the plugin; the analysis instantiates it by name. */
    public LibraryScopePlugin() {
        // The prefixes are read at the start of the analysis.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
    }

    @Override
    public void onStart() {
        final Solver current = this.solver;
        if (current == null) {
            throw new IllegalStateException("the plugin started before the solver was set");
        }
        final List<String> prefixes = CallGraphRun.analysedLibraries();
        if (prefixes.isEmpty()) {
            throw new IllegalStateException(
                    "the plugin " + LibraryScopePlugin.class.getName() + " runs only under the option " + OPTION);
        }
        current.getHierarchy()
                .allClasses()
                .filter(cls -> !analyses(prefixes, cls))
                .forEach(cls -> cls.getDeclaredMethods().forEach(current::addIgnoredMethod));
    }

    /**
     * Whether a scope analyses a class's bodies: an application class always, a library class when its internal name
     * starts with one of the prefixes.
     *
     * @param prefixes the analysed library prefixes, as internal names; not empty
     * @param cls the class
     * @return whether its bodies are processed
     */
    static boolean analyses(final List<String> prefixes, final JClass cls) {
        if (cls.isApplication()) {
            return true;
        }
        final String internal = cls.getName().replace('.', '/');
        for (final String prefix : prefixes) {
            if (internal.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
