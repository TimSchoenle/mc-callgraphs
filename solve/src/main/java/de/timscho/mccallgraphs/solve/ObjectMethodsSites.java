package de.timscho.mccallgraphs.solve;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.ir.stmt.Invoke;

/**
 * The record method sites {@link ObjectMethodsPlugin} saw: which it modelled, the site each generated call stands for,
 * and which it refused with the reason. The generated calls are in no method's code, so their edges reach the call
 * graph only through {@link #origin}. The plugin stores this in the analysis result under {@link #KEY}.
 */
public final class ObjectMethodsSites {

    /** The key of this in the pointer analysis result. */
    static final String KEY = ObjectMethodsSites.class.getName();

    private final Map<Invoke, Invoke> origins = new HashMap<>();
    /** Per generated call, its place among its site's generated calls, in the order the model generates them. */
    private final Map<Invoke, Integer> places = new HashMap<>();

    private final Set<Invoke> modelled = new HashSet<>();
    private final Map<Invoke, ObjectMethodsSiteModel.Refusal> refused = new HashMap<>();

    /** Creates an empty record, the one a run without the plugin reads. */
    public ObjectMethodsSites() {
        // Filled by the plugin while the analysis runs.
    }

    /**
     * Records a modelled site with the calls generated for it.
     *
     * @param site the invokedynamic site
     * @param calls the generated calls, in the order the model generates them
     */
    void addModelled(final Invoke site, final List<Invoke> calls) {
        this.modelled.add(site);
        for (int place = 0; place < calls.size(); place++) {
            this.origins.put(calls.get(place), site);
            this.places.put(calls.get(place), place);
        }
    }

    /**
     * Records a refused site.
     *
     * @param site the invokedynamic site
     * @param refusal the reason
     */
    void addRefused(final Invoke site, final ObjectMethodsSiteModel.Refusal refusal) {
        this.refused.put(site, refusal);
    }

    /**
     * Returns the site a generated call stands for.
     *
     * @param call a call
     * @return its site, or null if the call is not generated
     */
    @Nullable
    Invoke origin(final Invoke call) {
        return this.origins.get(call);
    }

    /**
     * Returns a generated call's place among the calls generated for its site: the model generates them in the order
     * of the bootstrap's getter arguments (a component's getter call before the call on the component), so the place
     * is read from the program, the same in every run.
     *
     * @param call a generated call
     * @return its place, from 0
     * @throws IllegalStateException if the call is not generated
     */
    int place(final Invoke call) {
        final Integer place = this.places.get(call);
        if (place == null) {
            throw new IllegalStateException("not a generated call: " + call);
        }
        return place;
    }

    /** Every generated call. */
    Set<Invoke> generatedCalls() {
        return Collections.unmodifiableSet(this.origins.keySet());
    }

    /**
     * Whether a site is modelled.
     *
     * @param site an invokedynamic site
     * @return true if the plugin generated its calls
     */
    boolean isModelled(final Invoke site) {
        return this.modelled.contains(site);
    }

    /**
     * Returns why a site was refused.
     *
     * @param site an invokedynamic site
     * @return the reason, or null if the plugin did not refuse it
     */
    ObjectMethodsSiteModel.@Nullable Refusal refusal(final Invoke site) {
        return this.refused.get(site);
    }
}
