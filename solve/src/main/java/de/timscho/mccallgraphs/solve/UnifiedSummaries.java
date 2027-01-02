package de.timscho.mccallgraphs.solve;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.PointerDescriptor;
import pascal.taie.analysis.pta.core.solver.Solver;

/**
 * The summaries of {@link VarHandlePlugin}'s coarse accesses shared by the objects whose instance fields Tai-e unifies
 * (the member objects of one kind, option {@code reflection-members-unify}): such objects have the same field pointers,
 * so one pair of summaries over the base of those pointers gives each field and each result exactly what a pair per
 * object gives it. An object whose fields are its own is its own base and keeps its own summaries.
 */
final class UnifiedSummaries {

    /**
     * The system property that turns the model on: {@code off} (the default), {@code on} or {@code verify}. Each mode
     * but {@code off} is a line of the run's key. {@code verify} is for tests: a run on a client refuses it.
     */
    static final String PROPERTY = "mccallgraphs.unifiedSummaries";

    /** The mode without the model, whose runs have the key they had before the model. */
    static final String OFF = "off";

    private static final String ON = "on";

    /** The mode that checks itself and counts what it shares, for tests. */
    static final String VERIFY = "verify";

    private record Link(Pointer source, Pointer target) {}

    /** What {@code verify} keeps. */
    private static final class Verify {
        private final UnifiedFields<CSObj, Pointer> fields = new UnifiedFields<>();
        private int phases;
        private long offers;
        private long sharedOffers;
        private UnifiedSummaryGraphCheck.@Nullable Checked last;
    }

    private final Set<Link> links = new HashSet<>();
    private final @Nullable Verify verify;

    private UnifiedSummaries(final boolean verify) {
        this.verify = verify ? new Verify() : null;
    }

    /**
     * The model the system property {@link #PROPERTY} asks for, or null when it is off.
     *
     * @throws IllegalArgumentException if the property has another value
     */
    static @Nullable UnifiedSummaries configured() {
        return switch (mode()) {
            case OFF -> null;
            case VERIFY -> new UnifiedSummaries(true);
            default -> new UnifiedSummaries(false);
        };
    }

    /**
     * The mode the system property {@link #PROPERTY} asks for.
     *
     * @throws IllegalArgumentException if the property has another value than a mode
     */
    static String mode() {
        final String mode = System.getProperty(PROPERTY, OFF);
        if (!mode.equals(OFF) && !mode.equals(ON) && !mode.equals(VERIFY)) {
            throw new IllegalArgumentException("not off, on or verify: " + PROPERTY + "=" + mode);
        }
        return mode;
    }

    /** The object whose instance fields the contents of an object are; the object itself for any other contents. */
    static CSObj baseOf(final CSObj object, final List<Pointer> contents) {
        return contents.getFirst() instanceof InstanceField field ? field.getBase() : object;
    }

    /**
     * The object that names the summaries of an object of several contents.
     *
     * @throws IllegalStateException with {@code verify}, if two objects of one base have different contents
     */
    CSObj keyOf(final CSObj object, final List<Pointer> contents) {
        final CSObj base = baseOf(object, contents);
        if (this.verify != null && !base.equals(object)) {
            this.verify.fields.check(base, contents);
        }
        return base;
    }

    /**
     * Whether a flow between a variable and a summary of an object named by a key is to be added: the first time when
     * other objects share the summary. A solver that is offered a known flow again looks through all flows of its
     * source, so a flow is offered once however many objects ask for it.
     */
    boolean isNew(final CSObj object, final CSObj key, final Pointer source, final Pointer target) {
        final boolean own = object.equals(key);
        if (this.verify != null) {
            this.verify.offers++;
            this.verify.sharedOffers += own ? 0 : 1;
        }
        if (own) {
            return true;
        }
        return this.links.add(new Link(source, target));
    }

    /** Whether the model checks itself ({@link #verify}). */
    boolean verifies() {
        return this.verify != null;
    }

    /**
     * With {@code verify}, checks the flows around the summaries of every shared base ({@link
     * UnifiedSummaryGraphCheck}). Called at a phase's end, when every object of a points-to set was delivered.
     *
     * @param arrivals every variable of coarse accesses in every context
     * @throws IllegalStateException if a check fails
     */
    void verify(
            final Solver solver,
            final BiFunction<CSObj, CSManager, List<Pointer>> contents,
            final PointerDescriptor stored,
            final PointerDescriptor loaded,
            final List<UnifiedSummaryGraphCheck.Arrival> arrivals) {
        if (this.verify != null) {
            this.verify.last = new UnifiedSummaryGraphCheck(solver, contents, stored, loaded).check(arrivals);
            this.verify.phases++;
        }
    }

    /** Logs the mode and, with {@code verify} only, what was shared and verified, and releases the links. */
    void finish(final Consumer<String> log) {
        if (this.verify == null) {
            log.accept("unified summaries: mode on");
        } else {
            log.accept("unified summaries: mode verify, " + this.links.size() + " shared links, "
                    + this.verify.sharedOffers + " shared of " + this.verify.offers + " offers");
            final UnifiedSummaryGraphCheck.Checked last = this.verify.last;
            log.accept("unified summaries verified at " + this.verify.phases + " phase ends"
                    + (last == null
                            ? ""
                            : ", at the last: " + last.bases() + " bases, " + last.members() + " members, "
                                    + last.summaries() + " summaries, " + last.links() + " links"));
        }
        this.links.clear();
    }
}
