package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.Type;

/**
 * Analysis plugin that writes the call graph when the analysis finishes: first the solved-fact export
 * ({@link SolvedExport}), then the graph built from that export and the world ({@link SolvedGraphDump}, which says what
 * the graph holds), so the graph the solve writes and the graph a replay of its export writes are the same text. A run
 * with a time limit is refused, since a partial fixpoint is no call graph. The client's methods are those of the
 * classes in the client jar ({@link ClientClasses}).
 */
public final class CallGraphDump implements Plugin {

    /**
     * The option of the analysis that limits its time; anything but the time limit {@link CallGraphRun} set for the
     * run (none, or that of a probe) is refused.
     */
    private static final String TIME_LIMIT = "time-limit";

    /** The option of the analysis under which the solver processes the bodies of application methods only. */
    private static final String ONLY_APP = "only-app";

    private @Nullable Solver solver;
    private @Nullable ClientClasses client;

    /** The calls of client methods the analysis reported unresolved. */
    private final Set<Invoke> unresolvedCalls = new HashSet<>();

    /** The methods whose bodies the analysis processed, so that their IR is built; an ignored body is not. */
    private final Set<JMethod> processed = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Creates the plugin; the analysis instantiates it by name. */
    public CallGraphDump() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
    }

    @Override
    public void onStart() {
        final int limit = require(this.solver).getOptions().getInt(TIME_LIMIT);
        if (limit != CallGraphRun.timeLimit()) {
            throw new IllegalStateException("the call graph needs the full fixpoint; remove the option " + TIME_LIMIT
                    + " (set to " + limit + ")");
        }
        try {
            this.client = ClientClasses.of(CallGraphRun.client());
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read the client jar", e);
        }
    }

    @Override
    public void onNewMethod(final JMethod method) {
        this.processed.add(method);
    }

    @Override
    public void onUnresolvedCall(final CSObj receiver, final Context context, final Invoke invoke) {
        if (this.clientClasses().contains(invoke.getContainer().getDeclaringClass())) {
            this.unresolvedCalls.add(invoke);
        }
    }

    /**
     * Writes the solved-fact export beside the call graph output, before the graph itself is written; the export
     * flags as processed the methods whose bodies this dump treats as processed ({@link SolvedExport#write}).
     *
     * @return the export written
     */
    private SolvedGraph writeSolvedExport(final Solver current, final ClientClasses clientClasses) {
        final Path output = CallGraphRun.output();
        final WriterStep step = WriterStep.begin("solved export");
        try {
            final SolvedGraph export = SolvedExport.write(
                    current,
                    clientClasses,
                    this.unresolvedCalls,
                    this.processed,
                    CallGraphRun.key(),
                    output.resolveSibling(output.getFileName() + SolvedFormat.DIRECTORY_SUFFIX));
            step.end();
            return export;
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot write the solved export", e);
        }
    }

    /**
     * Writes the solved-fact export and the call graph, except in a probe, whose fixpoint may be partial: a probe writes
     * neither, so no export of it can be current.
     */
    @Override
    public void onFinish() {
        try {
            this.finish();
        } finally {
            RunLog.line(WriterThreads.told());
        }
    }

    private void finish() {
        final @Nullable AfterSolve after = require(this.solver).getResult().getResult(AfterSolve.KEY);
        if (after == null) {
            this.writeUnlessProbe(() -> {});
            return;
        }
        try {
            this.writeUnlessProbe(after::exported);
        } catch (final RuntimeException | Error e) {
            // the facts of the solve are whole all the same
            after.release();
            try {
                after.join();
            } catch (final IllegalStateException facts) {
                e.addSuppressed(facts);
            }
            throw e;
        }
        after.release();
        after.join();
    }

    private void writeUnlessProbe(final Runnable exported) {
        if (CallGraphRun.timeLimit() == CallGraphRun.NO_TIME_LIMIT) {
            this.writeExportAndGraph(exported);
        }
    }

    /**
     * Writes the solved-fact export and the call graph of the finished analysis, the graph from the export
     * ({@link SolvedGraphDump}) under the pending key.
     *
     * @param exported told when the export is written: nothing asks the solver after that
     * @throws IllegalStateException if the analysis found a call it has no way to enter ({@link UpcallPlugin#REFUSED}):
     *     the export is then kept as a refused one, and no graph and no key are written
     */
    private void writeExportAndGraph(final Runnable exported) {
        final Solver current = require(this.solver);
        final ClientClasses clientClasses = this.clientClasses();
        final SolvedGraph export = this.writeSolvedExport(current, clientClasses);
        exported.run();
        requireCovered(current);
        final CallGraphReplay replay = CallGraphReplay.resolve(export, current.getHierarchy());
        final SolvedGraphDump.Run run = new SolvedGraphDump.Run(
                CallGraphRun.client(),
                clientClasses,
                CallGraphRun.entries(),
                CallGraphRun.roots(),
                current.getOptions().getBoolean(ONLY_APP),
                CallGraphRun.analysedLibraries(),
                current.getResult().hasResult(NoServerPlugin.KEY));
        try {
            SolvedGraphDump.writer(export, replay, current.getHierarchy(), run)
                    .writePending(CallGraphRun.output(), CallGraphRun.key());
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot write the call graph", e);
        }
    }

    private static void requireCovered(final Solver current) {
        if (!current.getResult().hasResult(UpcallPlugin.REFUSED)) {
            return;
        }
        final Set<String> refused = current.getResult().getResult(UpcallPlugin.REFUSED);
        if (!refused.isEmpty()) {
            final String found = String.join(System.lineSeparator(), refused);
            final Path export = CallGraphRun.exportOf(CallGraphRun.output());
            final IllegalStateException refusal = new IllegalStateException("the analysis cannot enter " + found
                    + System.lineSeparator() + "the solved export is moved to " + CallGraphRun.refused(export));
            try {
                CallGraphRun.refuse(export);
            } catch (final IOException e) {
                refusal.addSuppressed(e);
            }
            throw refusal;
        }
    }

    /**
     * Returns the solver, which the analysis sets before any other call.
     *
     * @param solver the solver set, or null before
     * @return the solver
     * @throws IllegalStateException if it is not set
     */
    static Solver require(final @Nullable Solver solver) {
        if (solver == null) {
            throw new IllegalStateException("the analysis did not set the solver");
        }
        return solver;
    }

    /** The client's classes, which {@link #onStart} reads before the analysis reports any call. */
    private ClientClasses clientClasses() {
        final ClientClasses classes = this.client;
        if (classes == null) {
            throw new IllegalStateException("the analysis did not start the plugin");
        }
        return classes;
    }

    /**
     * Returns the key of a method: {@code owner#name(desc)} with the owner's internal name.
     *
     * @param method the method
     * @return the key
     */
    static String key(final JMethod method) {
        final StringBuilder text =
                new StringBuilder(method.getDeclaringClass().getName().replace('.', '/'));
        text.append('#').append(method.getName()).append('(');
        method.getParamTypes().forEach(parameter -> text.append(descriptor(parameter)));
        return text.append(')').append(descriptor(method.getReturnType())).toString();
    }

    /**
     * Returns the descriptor of a type, as a class file writes it.
     *
     * @param type the type
     * @return the descriptor
     */
    static String descriptor(final Type type) {
        if (type instanceof ArrayType array) {
            return "[" + descriptor(array.elementType());
        }
        return switch (type.getName()) {
            case "void" -> "V";
            case "boolean" -> "Z";
            case "byte" -> "B";
            case "char" -> "C";
            case "short" -> "S";
            case "int" -> "I";
            case "long" -> "J";
            case "float" -> "F";
            case "double" -> "D";
            default -> "L" + type.getName().replace('.', '/') + ";";
        };
    }
}
