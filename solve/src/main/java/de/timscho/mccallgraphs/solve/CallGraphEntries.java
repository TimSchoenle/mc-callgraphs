package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.HeapModel;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.solver.DeclaredParamProvider;
import pascal.taie.analysis.pta.core.solver.EntryPoint;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.core.solver.SpecifiedParamProvider;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.util.LeftOut;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Analysis plugin that adds the further entry methods of the run (beside the main class, which the analysis adds
 * itself): the profile's entries ({@link CallGraphRun#ENTRIES}) and the fingerprint roots ({@link CallGraphRun#ROOTS}).
 * A profile entry or a root that the analysed program does not declare as a concrete method fails the run, the
 * exception naming every such root: the roots are the release's own ({@code FingerprintRoots}), so a root the release
 * lacks is a defect of the roots (a method of another release's manifest) or of a manifest (an abstract method), never
 * left out silently. An instance root that no client object can be the receiver of is listed at {@code WARNING}.
 *
 * <p>Each entry receives objects of its declared parameter types. An instance entry receives as {@code this} one object
 * of each concrete client class that may be its receiver, so that its calls on {@code this} have targets also when
 * its declaring class is abstract or an interface: for a constructor or a private method each concrete client
 * subclass of the declaring class (the declaring class included), for any other method each concrete client subclass
 * on which a virtual call of the method selects it; a concrete declaring class outside the client keeps its own
 * receiver too. Premise: the receiver of an entry is an object of a client class (library subclasses of client classes
 * are not modelled), and the object's fields start empty (as for the declared parameter objects); the object of a
 * class is shared by every entry, so what one entry stores into {@code this} reaches the others on that class.
 *
 * <p>When the options run {@link NoServerPlugin}, a class no object of which exists under its no-server premise (every
 * constructor needs the server, {@link ServerSideClasses}, which states the premise) receives no object: a server-side
 * client class such as the integrated server's player would otherwise make its overrides targets of every root it
 * inherits. The classes so left out are listed at {@code INFO} with their constructors.
 */
public final class CallGraphEntries implements Plugin {

    /** The allocation the receiver objects stand for; one object per class, shared by every entry. */
    private static final String RECEIVER = "entry receiver";

    /** The analysis option that lists the plugins the run takes. */
    private static final String PLUGINS = "plugins";

    private static final System.Logger LOG = System.getLogger(CallGraphEntries.class.getName());

    private @Nullable Solver solver;

    /** Creates the plugin; the analysis instantiates it by name. */
    public CallGraphEntries() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
    }

    @Override
    public void onStart() {
        final Solver current = CallGraphDump.require(this.solver);
        final ClientClasses client;
        try {
            client = ClientClasses.of(CallGraphRun.client());
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read the client jar", e);
        }
        final @Nullable ServerSideClasses serverSide = serverSide(current, client);
        for (final String entry : CallGraphRun.entries()) {
            final JMethod method = find(current, entry);
            if (method == null) {
                throw new IllegalStateException("the analysed program declares no concrete entry " + entry);
            }
            add(current, client, serverSide, method);
        }
        final List<JMethod> roots = new ArrayList<>(CallGraphRun.roots().size());
        final List<String> absent = new ArrayList<>();
        for (final String root : CallGraphRun.roots()) {
            final JMethod method = find(current, root);
            if (method == null) {
                absent.add(root);
            } else {
                roots.add(method);
            }
        }
        if (!absent.isEmpty()) {
            throw new IllegalStateException("the analysed program declares no concrete method for " + absent.size()
                    + " fingerprint roots (a root of another release's manifest, or an abstract one): " + absent);
        }
        final List<String> withoutReceiver = new ArrayList<>();
        for (final JMethod method : roots) {
            if (!add(current, client, serverSide, method)) {
                withoutReceiver.add(CallGraphDump.key(method));
            }
        }
        log(roots.size(), serverSide, withoutReceiver);
    }

    /** Logs the number of roots, the classes left without an entry object and the roots without a receiver. */
    private static void log(
            final int roots, final @Nullable ServerSideClasses serverSide, final List<String> withoutReceiver) {
        LOG.log(System.Logger.Level.INFO, "fingerprint roots: {0}", roots);
        if (serverSide != null && !serverSide.found().isEmpty()) {
            LOG.log(
                    System.Logger.Level.INFO,
                    "{0} client classes receive no entry object, every constructor needs the server: {1}",
                    serverSide.found().size(),
                    serverSide.found());
        }
        if (!withoutReceiver.isEmpty()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "{0} instance fingerprint roots have no client receiver, so their calls on this have no targets:"
                            + " {1}",
                    withoutReceiver.size(),
                    withoutReceiver);
        }
    }

    /**
     * Returns whether a mock object is one of the entry receivers this plugin creates.
     *
     * @param object the mock object
     * @return whether it stands for the receiver allocation of the entries
     */
    static boolean isReceiver(final MockObj object) {
        return Descriptor.ENTRY_DESC.equals(object.getDescriptor()) && RECEIVER.equals(object.getAllocation());
    }

    /**
     * The classes without objects under the no-server premise, or null if the options do not run {@link NoServerPlugin},
     * so that the premise does not hold for the run.
     */
    private static @Nullable ServerSideClasses serverSide(final Solver solver, final ClientClasses client) {
        if (!(solver.getOptions().get(PLUGINS) instanceof List<?> plugins)) {
            throw new IllegalStateException("the analysis options hold no plugin list: " + solver.getOptions());
        }
        if (!plugins.contains(NoServerPlugin.class.getName())) {
            return null;
        }
        final ClassHierarchy hierarchy = solver.getHierarchy();
        return new ServerSideClasses(
                hierarchy, NoServerPlugin.serverType(hierarchy, CallGraphRun.serverGetter()), client);
    }

    /** Whether a class can have objects of its own: neither abstract nor an interface. */
    private static boolean concrete(final JClass type) {
        return !type.isAbstract() && !type.isInterface();
    }

    /** Whether objects of a class may exist: always without the premise, else unless it is a server-side class. */
    private static boolean exists(final @Nullable ServerSideClasses serverSide, final JClass type) {
        return serverSide == null || !serverSide.contains(type);
    }

    /**
     * Adds an entry; returns false for an instance method no client object can be the receiver of.
     *
     * @param serverSide the classes without objects under the no-server premise, or null if the run does not take it
     */
    private static boolean add(
            final Solver solver,
            final ClientClasses client,
            final @Nullable ServerSideClasses serverSide,
            final JMethod method) {
        final HeapModel heap = solver.getHeapModel();
        final SpecifiedParamProvider.Builder parameters =
                new SpecifiedParamProvider.Builder(method).setDelegate(new DeclaredParamProvider(method, heap, 0));
        boolean received = method.isStatic();
        if (!method.isStatic()) {
            final ClassHierarchy hierarchy = solver.getHierarchy();
            final boolean virtual = !method.isConstructor() && !method.isPrivate();
            for (final JClass type : hierarchy.getAllSubclassesOf(method.getDeclaringClass())) {
                if (concrete(type)
                        && (client.contains(type) || type.equals(method.getDeclaringClass()))
                        && (!virtual || method.equals(hierarchy.dispatch(type, method.getRef())))) {
                    if (exists(serverSide, type)) {
                        parameters.addThisObj(heap.getMockObj(Descriptor.ENTRY_DESC, RECEIVER, type.getType()));
                        received = true;
                    } else {
                        solver.getLeftOut().add(CallGraphRun.SERVER_GETTER_LINE, method, LeftOut.THIS, type);
                    }
                }
            }
        }
        solver.addEntryPoint(new EntryPoint(method, parameters.build()));
        return received;
    }

    /** The concrete method a key names in the analysed program, or null if it declares none. */
    private static @Nullable JMethod find(final Solver solver, final String entry) {
        final int hash = entry.indexOf('#');
        if (hash <= 0) {
            throw new IllegalArgumentException("not a method key owner#name(desc): " + entry);
        }
        final JClass type =
                solver.getHierarchy().getClass(entry.substring(0, hash).replace('/', '.'));
        if (type != null) {
            for (final JMethod method : type.getDeclaredMethods()) {
                if (CallGraphDump.key(method).equals(entry) && !method.isAbstract()) {
                    return method;
                }
            }
        }
        return null;
    }
}
