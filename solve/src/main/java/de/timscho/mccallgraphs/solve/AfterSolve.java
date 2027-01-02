package de.timscho.mccallgraphs.solve;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.InvokeInstanceExp;

/**
 * Lets the raw facts be written beside the solved export and the call graph, on a thread of their own, once the solve is
 * finished. {@link RawFacts2} starts it if {@link CallGraphDump} is the very next plugin, and leaves it under {@link #KEY};
 * {@link CallGraphDump} says when the export is written and waits for the facts at its end.
 *
 * <p>The solver is no structure for two threads: some of its readings write. Three rules keep the threads apart.
 *
 * <ul>
 *   <li>A points-to set counts itself anew at the first question after a change, and rebuilds itself while it does.
 *       {@link #settle} asks every set once, before the second thread starts.
 *   <li>The solver makes the entry of a call, a node or a variable that it does not have yet when one asks for it. Until
 *       the export is written only the export's thread may ask so ({@link #exported}); the variables it asks for are
 *       made in {@link #settle}, as the facts walk through the variables meanwhile. From then on only the facts' thread
 *       may: the graph is made from the export and does not ask the solver.
 *   <li>The class hierarchy keeps its answers which method a call selects: both threads ask under its lock. A new class
 *       would change more than those answers; {@link #join} refuses a result beside which one was made.
 * </ul>
 */
final class AfterSolve {

    /** The key of the solver's results under which the work beside stands. */
    static final String KEY = AfterSolve.class.getName();

    /** Work that may fail in any way. */
    interface Work {
        void run() throws Exception;
    }

    private final Thread owner = Thread.currentThread();
    private final CountDownLatch exported = new CountDownLatch(1);
    private @Nullable Thread beside;
    private volatile @Nullable Throwable failure;
    private volatile boolean isWhole;
    private @Nullable Solver solver;
    private long classes;

    /** Starts the work on a thread of its own; it ends the program only when it is done, whatever happens to this thread. */
    void start(final String name, final Solver current, final Work work) {
        if (this.beside != null) {
            throw new IllegalStateException("there is work beside already: " + this.beside.getName());
        }
        final WriterStep step = WriterStep.begin("sets settled");
        settle(current);
        this.solver = current;
        step.end();
        this.classes = current.getHierarchy().allClasses().count();
        final Thread thread = new Thread(
                () -> {
                    try {
                        work.run();
                    } catch (final Throwable e) {
                        // told by join(), or here if nobody comes to join
                        this.failure = e;
                        RunLog.line("BESIDE " + name + " FAILED " + e);
                    }
                },
                name);
        thread.setDaemon(false);
        this.beside = thread;
        thread.start();
    }

    /** Asks every set for its size and makes the variables that the export asks for. */
    static void settle(final Solver solver) {
        final CSManager manager = solver.getCSManager();
        solver.getCallGraph().edges().forEach(edge -> {
            final CSCallSite site = edge.getCallSite();
            if (site.getCallSite().getInvokeExp() instanceof InvokeInstanceExp instance) {
                manager.getCSVar(site.getContext(), instance.getBase());
            }
        });
        manager.pointers().forEach(AfterSolve::settle);
        manager.mockPointers().forEach(AfterSolve::settle);
    }

    private static void settle(final Pointer pointer) {
        final PointsToSet set = pointer.getPointsToSet();
        if (set != null) {
            set.size();
        }
    }

    /** The export is written: from now on the solver belongs to the work beside. */
    void exported() {
        this.isWhole = true;
        this.release();
    }

    /** Whether the export was written; then the solver has every call of every reached method. */
    boolean isExported() {
        return this.isWhole;
    }

    /** No export will come any more: the solver belongs to the work beside all the same. */
    void release() {
        this.exported.countDown();
    }

    /** Waits until the solver belongs to the caller; a thread that ended without a word asks nothing any more. */
    void awaitExported() throws InterruptedException {
        boolean isFree = false;
        while (!isFree) {
            isFree = this.exported.await(1, TimeUnit.SECONDS) || !this.owner.isAlive();
        }
    }

    /**
     * Waits for the work beside.
     *
     * @throws IllegalStateException if it failed, with the failure as its cause, or if a class was made meanwhile
     */
    void join() {
        final Thread thread = this.beside;
        if (thread == null) {
            return;
        }
        try {
            final WriterStep step = WriterStep.begin("wait for " + thread.getName());
            thread.join();
            step.end();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + thread.getName(), e);
        }
        final Throwable failed = this.failure;
        if (failed != null) {
            throw new IllegalStateException(thread.getName() + " failed", failed);
        }
        final long now =
                CallGraphDump.require(this.solver).getHierarchy().allClasses().count();
        if (now != this.classes) {
            throw new IllegalStateException(
                    "REFUSED: " + (now - this.classes) + " classes were made while two threads read the program");
        }
    }
}
