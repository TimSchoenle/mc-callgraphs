package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import pascal.taie.World;
import pascal.taie.language.classes.JMethod;

/** The methods of the client jar's classes ({@link ClientClasses}) of the running analysis, for a context selector. */
public final class ClientMethods {

    private ClientMethods() {}

    /**
     * Returns whether a method is declared by a class of the running analysis's client jar.
     *
     * @return the predicate
     * @throws IllegalStateException if no analysis runs under {@link CallGraphRun}
     * @throws UncheckedIOException if the client jar cannot be read
     */
    public static Predicate<JMethod> ofRunningAnalysis() {
        final ClientClasses classes = clientClasses();
        return method -> classes.contains(method.getDeclaringClass());
    }

    /**
     * Returns whether a method is declared by a class of the running analysis's client jar whose internal name starts
     * with one of the run's fingerprint scopes ({@link CallGraphRun#SCOPES}).
     *
     * @return the predicate
     * @throws IllegalStateException if no analysis runs under {@link CallGraphRun}, the run has no fingerprint scopes,
     *     or one of them matches no class of the client jar
     * @throws UncheckedIOException if the client jar cannot be read
     */
    public static Predicate<JMethod> inScopesOfRunningAnalysis() {
        final List<String> scopes = CallGraphRun.scopes();
        if (scopes.isEmpty()) {
            throw new IllegalStateException("the run has no fingerprint scopes to give contexts to");
        }
        final Set<String> scoped = clientClasses().inScopes(scopes);
        return method -> scoped.contains(method.getDeclaringClass().getName());
    }

    /**
     * Returns whether a method is declared by an analysed class (the client's, the JDK's or a library's) whose internal
     * name starts with one of the run's further context classes ({@link CallGraphRun#CONTEXT_CLASSES}).
     *
     * @return the predicate, empty when the run names no further context classes
     * @throws IllegalStateException if no analysis runs under {@link CallGraphRun}
     */
    public static Optional<Predicate<JMethod>> inContextClassesOfRunningAnalysis() {
        final List<String> prefixes = CallGraphRun.contextClasses();
        return prefixes.isEmpty() ? Optional.empty() : Optional.of(inContextClasses(prefixes));
    }

    /**
     * Returns whether a method is a library callback caller ({@link LibraryCallbacks}) of the running analysis's
     * program, when the run sets {@link CallGraphRun#LIBRARY_CALLBACKS_OPTION}.
     *
     * @return the predicate, empty when the run does not set the option
     * @throws IllegalStateException if no analysis runs under {@link CallGraphRun}
     * @throws UncheckedIOException if the client jar cannot be read
     */
    public static Optional<Predicate<JMethod>> libraryCallbacksOfRunningAnalysis() {
        if (!CallGraphRun.libraryCallbacks()) {
            return Optional.empty();
        }
        return Optional.of(
                new LibraryCallbacks(clientClasses()::contains, World.get().getClassHierarchy()));
    }

    /**
     * Returns whether the running analysis gives the library callback callers their call-site contexts only at call
     * sites in client methods (the value {@code client-sites} of {@link CallGraphRun#LIBRARY_CALLBACKS_OPTION}).
     *
     * @return whether a call from library code leaves a callback caller under the empty context
     * @throws IllegalStateException if no analysis runs under {@link CallGraphRun}
     */
    public static boolean libraryCallbacksAtClientSitesOnly() {
        return CallGraphRun.libraryCallbacksAtClientSitesOnly();
    }

    /**
     * Returns whether a method is declared by a class whose internal name starts with one of the prefixes.
     *
     * @param prefixes the internal name prefixes
     * @return the predicate
     */
    static Predicate<JMethod> inContextClasses(final List<String> prefixes) {
        final String[] binary =
                prefixes.stream().map(prefix -> prefix.replace('/', '.')).toArray(String[]::new);
        return method -> {
            final String name = method.getDeclaringClass().getName();
            for (final String prefix : binary) {
                if (name.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        };
    }

    private static ClientClasses clientClasses() {
        try {
            return ClientClasses.of(CallGraphRun.client());
        } catch (final IOException e) {
            throw new UncheckedIOException("the client jar of the running analysis cannot be read", e);
        }
    }
}
