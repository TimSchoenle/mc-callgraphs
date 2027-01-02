package de.timscho.mccallgraphs.solve;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import pascal.taie.ir.stmt.Invoke;

/**
 * The {@code VarHandle} access sites the plugin {@code VarHandlePlugin} could not resolve to one field or array
 * element, and its {@code Unsafe} reference access sites, stored in the analysis result. The plugin modelled each
 * coarsely; the dump lists the client ones.
 */
final class VarHandleSites {

    /** The key of the sites in the analysis result. */
    static final String KEY = VarHandleSites.class.getName();

    private final Set<Invoke> unresolved = new HashSet<>();
    private final Map<Invoke, Set<String>> resolved = new HashMap<>();
    private final Set<Invoke> serial = new HashSet<>();
    private final Set<Invoke> encapsulated = new HashSet<>();
    private long coarseEdges;
    private long coarseBaseObjects;

    /**
     * Records an {@code Unsafe} access site inside an encapsulated member of the JDK, whose coarse model waits for a
     * call the JVM may take into the member (it is recorded as unresolved too once that call arrives).
     */
    void addEncapsulated(final Invoke site) {
        this.encapsulated.add(site);
    }

    /** The access sites inside encapsulated members of the JDK, read only. */
    Set<Invoke> encapsulated() {
        return Collections.unmodifiableSet(this.encapsulated);
    }

    /** Counts the objects a coarse access's object variable received, summed over its variables and contexts. */
    void addCoarseBaseObjects(final long objects) {
        this.coarseBaseObjects += objects;
    }

    /** The objects the object variables of the coarse accesses received, summed over the variables and contexts. */
    long coarseBaseObjects() {
        return this.coarseBaseObjects;
    }

    /** Records an access site the plugin modelled by the serializable fields of each object. */
    void addSerial(final Invoke site) {
        this.serial.add(site);
    }

    /** The access sites modelled by the serializable fields of each object, read only. */
    Set<Invoke> serial() {
        return Collections.unmodifiableSet(this.serial);
    }

    /** Counts one flow edge the coarse model of the unresolved accesses added. */
    void addCoarseEdge() {
        this.coarseEdges++;
    }

    /** The number of flow edges the coarse model of the unresolved accesses added. */
    long coarseEdges() {
        return this.coarseEdges;
    }

    /** Records a handle an access site was resolved to: the field, or {@code []} for the elements of an array. */
    void addResolved(final Invoke site, final String handle) {
        this.resolved.computeIfAbsent(site, _ -> new TreeSet<>()).add(handle);
    }

    /** The handles of each resolved access site, read only. */
    Map<Invoke, Set<String>> resolved() {
        return Collections.unmodifiableMap(this.resolved);
    }

    /** Records an access site whose handle was not resolved. */
    void addUnresolved(final Invoke site) {
        this.unresolved.add(site);
    }

    /** The unresolved sites, read only. */
    Set<Invoke> unresolved() {
        return Collections.unmodifiableSet(this.unresolved);
    }
}
