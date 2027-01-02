package de.timscho.mccallgraphs.solve;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import pascal.taie.World;
import pascal.taie.config.LoggerConfigs;
import pascal.taie.language.classes.ClassHierarchy;

/**
 * Runs the call graph analysis of a game version in this JVM, or checks that its cached call graph is current.
 *
 * <pre>
 *   CallGraphRun run|check|replay out work client plugin profile command roots scopes serverGetter clientSideGetter clientJava [lib|coordinate|jar ...] [taie|coordinate|jar ...]
 *   CallGraphRun verify out
 * </pre>
 *
 * <p>{@code replay} writes the graph from a solved export ({@link #replay}) without the analysis: the export beside
 * {@code out}, or the one the system property {@value #EXPORT} names.
 *
 * <p>{@code out} is the version's call graph directory, {@code work} a scratch directory for the analysis's own
 * output, {@code plugin} this project's class path entry (its jar), {@code profile} the properties file naming the
 * {@code main} class, the further {@code entries} (method keys separated by white space; {@code entries.<release>} adds
 * those of the release the system property {@value #RELEASE} names) and the analysis
 * {@code options} (a checked-in {@code options.<release>} line is applied before the run reads the
 * file, so this class's bytecode and every other release's key stay as they
 * are; the run never reads {@code options.<release>}), {@code command} the command that brings the graph up to date, {@code roots} a file of the
 * fingerprint roots (one method key per line, further methods the analysis starts from in this release, each a
 * key line), which are entries of the analysis too and fail it where the client declares no concrete method
 * ({@link CallGraphEntries}); a first line {@code carried-from <release>} says the roots are carried forward from that
 * release's manifest (all, or for a partly ported release some) and is the key line {@code roots-carried-from <release>},
 * {@code scopes} a file of the fingerprint scopes (one internal name
 * prefix per line, the classes the fingerprint walks follow calls into), where the selector of {@code cs:k-scopeHybrid}
 * gives contexts, {@code serverGetter} a file of the probe profile's server getter (one method key, or empty), whose
 * return type {@link NoServerPlugin} takes as the server when the options run it (then the getter is a key line too),
 * {@code clientSideGetter} a file of the probe profile's client-side getter (one method key, or empty): when it names
 * one, the premise that every level the client analyses is client-side holds, the analysis reads a copy of the client
 * with the getter's tests folded ({@link ClientSideFold}), and the getter is a key line.
 * {@code clientJava} is the feature number of the Java release the client runs on, by its release's metadata: the
 * client and the libraries are read as that Java reads them ({@link MultiReleaseJars}), and it is a key line.
 * Each {@code lib} jar is a library
 * of the client, each {@code taie} jar one of the analysis's run time class path. The analysed JDK is the one this
 * JVM runs on.
 *
 * <p>{@code run} computes the key: equal to the cached {@code key.txt}, nothing runs; otherwise the analysis runs and
 * its plugin {@link CallGraphDump} writes the graph under a pending key and the solved export. {@code verify}, in a JVM
 * of its own started after the analysis's JVM exited, verifies that export and only then makes the graph current
 * ({@link #verifyExport}), so the analysis's JVM never decodes the export. {@code check} fails with the command when
 * the key differs and never starts the analysis.
 *
 * <p>With the system property {@value #PROBE_SECONDS} (a positive count of seconds) {@code run} is a probe: the analysis
 * runs whatever the key, stops after that time limit (its fixpoint then partial) and writes no call graph and no solved
 * export, so a probe never makes a cached graph current. The run's own evidence (the GC log, the solver's progress
 * lines, a flight recording) is the probe's output.
 */
public final class CallGraphRun {

    /** System property: the version's call graph directory. */
    static final String OUTPUT = "mccallgraphs.output";

    /** System property: the client jar. */
    static final String CLIENT = "mccallgraphs.client";

    /** System property: the further entry methods, separated by {@code |}. */
    static final String ENTRIES = "mccallgraphs.entries";

    /** System property: the fingerprint roots, separated by {@code |}. */
    static final String ROOTS = "mccallgraphs.roots";

    /** System property the build sets: the release the run is for, which selects the profile's release entries. */
    static final String RELEASE = "mccallgraphs.release";

    /**
     * System property the build sets: the directory of the library data (the Tai-e fork's option {@code library-data}),
     * whose directories of the program's jars are in the key ({@link HandReadTables#libraryDataLines}).
     */
    static final String LIBRARY_DATA = "mccallgraphs.libraryData";

    /** The start of a profile property naming further entries of one release: {@code entries.<release>}. */
    static final String ENTRIES_OF_RELEASE = "entries.";

    /** System property: the fingerprint scopes, separated by {@code |}. */
    static final String SCOPES = "mccallgraphs.scopes";

    /**
     * The analysis option (an option of the run, which the run takes out before it hands the options to the analysis, as
     * the analysis refuses an unknown key: {@link #taieOptions}) naming the further classes the selector
     * of {@code cs:k-scopeHybrid} gives contexts beyond the fingerprint scopes: a list {@code [prefix,...]} of internal
     * name prefixes, matched against every analysed class (the JDK's and the libraries' too). Like every option it is
     * part of the key.
     */
    static final String CONTEXT_CLASSES_OPTION = "context-classes";

    /** System property: the further context classes of the running analysis, separated by {@code |}. */
    static final String CONTEXT_CLASSES = "mccallgraphs.contextClasses";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) that
     * gives the library callback callers ({@link LibraryCallbacks}) the call-site contexts of the further context
     * classes under {@code cs:k-scopeHybrid}: {@code true} at every call site, {@value #LIBRARY_CALLBACKS_CLIENT_SITES}
     * only at a call site in a client method (a call from library code takes the empty context, so a callback caller is
     * never split under another library method's context). Unset, they are analysed under the empty context.
     */
    static final String LIBRARY_CALLBACKS_OPTION = "context-library-callbacks";

    /** The value of {@value #LIBRARY_CALLBACKS_OPTION} that limits the callback callers' contexts to client sites. */
    static final String LIBRARY_CALLBACKS_CLIENT_SITES = "client-sites";

    /**
     * System property: the value of {@value #LIBRARY_CALLBACKS_OPTION} of the running analysis, empty when it does not
     * set it.
     */
    static final String LIBRARY_CALLBACKS = "mccallgraphs.libraryCallbacks";

    /**
     * The analysis option (an option of the run, taken out like {@value #CONTEXT_CLASSES_OPTION} and part of the key) that
     * folds the {@code instanceof} tests of the classes the premises leave without an instance
     * ({@link InstancelessClasses}) in the folded client: {@code true}, or {@code verify}, which also runs
     * {@link InstanceOfFoldVerifier}. Unset, nothing is folded. It needs the plugin {@link NoServerPlugin} and both
     * getters.
     */
    static final String INSTANCE_OF_FOLD_OPTION = "instance-of-fold";

    /** The name of the premise that no server object exists: its line in the key of the run. */
    static final String SERVER_GETTER_LINE = "server-getter";

    /** The name of the premise that every level is client-side: its line in the key of the run. */
    static final String CLIENT_SIDE_GETTER_LINE = "client-side-getter";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #INSTANCE_OF_FOLD_OPTION}, which
     * it needs) that names further classes without an instance ({@link InstancelessClasses}): a list {@code [type,...]}
     * of internal names of client classes, each a premise with all its subclasses.
     */
    static final String INSTANCELESS_TYPES_OPTION = "instanceless-types";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}: {@code true} leaves out a coarse {@code Unsafe} load that stores nothing and whose
     * result is only compared by reference or not used. Unset, such a load is coarse.
     */
    static final String UNSAFE_COMPARE_LOADS_OPTION = "unsafe-compare-loads";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}: {@code true} makes a coarse {@code Unsafe} access whose object argument the bytecode
     * types as a reference array an access of that array's elements only. Unset, such an access is coarse.
     */
    static final String UNSAFE_ARRAY_ELEMENTS_OPTION = "unsafe-array-elements";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}, under premise field-offsets-have-a-field (every field offset that code outside the JDK obtains, from
     * {@code sun.misc} or {@code jdk.internal.misc} {@code Unsafe}, is of a field that has a {@code Field} object) and
     * the pin of its sites in the analysed jars ({@link UnsafeOffsetUses}), which refuses the run on a site nobody read:
     * {@code true} keeps a coarse {@code sun.misc.Unsafe} access out of the fields core reflection never returns and
     * of the fields of record classes. Unset, it reaches every reference field.
     */
    static final String UNSAFE_SUN_MISC_OFFSETS_OPTION = "unsafe-sun-misc-offsets";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}: {@code true} makes a coarse access inside the JDK's {@code AtomicReferenceFieldUpdater}
     * implementation reach only the volatile reference fields of its objects ({@link UpdaterOffsetFields}). Unset, it
     * reaches every reference field and array element.
     */
    static final String UNSAFE_UPDATER_FIELDS_OPTION = "unsafe-updater-fields";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}: {@code true} models a reflective call edge, or a plain call edge from a site the plugin
     * does not model, into a pass-through method of {@code Unsafe} or of the JDK's updater as a coarse access at that
     * call site in the edge's caller context. Unset, such an edge turns the accesses inside the method coarse in every
     * context.
     */
    static final String UNSAFE_UNMODELLED_AT_SITE_OPTION = "unsafe-unmodelled-at-site";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}, together with {@value #UNSAFE_SUN_MISC_OFFSETS_OPTION} (its premise and pin): {@code true}
     * makes a coarse {@code sun.misc.Unsafe} access on an object that is no array and no static field base reach only
     * the fields that a reached offset call ({@code objectFieldOffset}, {@code staticFieldOffset},
     * {@code staticFieldBase}) names by its constants or by the row of its method, read from the bytecode. Unset, or
     * without that option, it reaches every field the other option leaves.
     */
    static final String UNSAFE_OFFSET_UNIVERSE_OPTION = "unsafe-offset-universe";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}, used with {@value #UNSAFE_OFFSET_UNIVERSE_OPTION}: {@code true} gives an object one
     * universe stored summary per declared type of its linked universe fields, and the stored values flow into each
     * through that type's filter, so a summary holds only what a field linked to it can hold. Every field receives the
     * same objects as with one summary per object. Unset, an object has one stored summary that takes every stored value.
     */
    static final String UNSAFE_UNIVERSE_TYPED_SUMMARIES_OPTION = "unsafe-universe-typed-summaries";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}: {@code true} counts a class as the JDK's, whose {@code setAccessible} may open an
     * encapsulated JDK member and whose {@code jdk.internal.misc.Unsafe} offsets are the JDK's own, exactly when its
     * package is a package of the analysed JDK image ({@link JdkImagePackages}). Unset, a class of a named module or of
     * a package under one of the JDK's package prefixes counts, libraries in such packages ({@code com.sun.jna}) too.
     */
    static final String JDK_CALLER_BY_ORIGIN_OPTION = "jdk-caller-by-origin";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}: {@code true} makes a coarse access reach no element of an array the analysis models as
     * non-functional (the merged zero-length array of each type), whose elements the solver's own array store and load
     * rules never reach either. Unset, it reaches the elements of every reference array.
     */
    static final String UNSAFE_SKIP_NONFUNCTIONAL_ARRAYS_OPTION = "unsafe-skip-nonfunctional-arrays";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}'s serialization field reflector model: {@code true} reads a class's
     * {@code serialPersistentFields} also when its static initialiser runs code before the store whose call closure
     * cannot look the class's descriptor up ({@link InitialiserClosure}; premise register-natives-no-serial-lookup for {@code registerNatives}
     * and {@code initIDs}). Unset, any such code leaves the value unread (every field of the class kept).
     */
    static final String SERIAL_FIELDS_CLOSURE_OPTION = "serial-fields-closure";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}'s serialization field reflector model: {@code true} lets the reflector store into a field
     * only the objects {@code ObjectInputStream#readObject0} can return ({@link DeserializableValues}: arrays, objects of
     * serializable classes and of classes that may stand for one, and the results of {@code readResolve} and of a
     * subclass's {@code resolveObject}). Unset, every object of the stored variable reaches the field its type admits.
     */
    static final String SERIAL_STORES_DESERIALIZABLE_OPTION = "serial-stores-deserializable";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}'s serialization field reflector model: {@code true} lets the reflector store only into the
     * objects a stream makes itself, which the JDK's own code names ({@link StreamFilledObjects}), and marks the calls
     * whose result a stream decides as not wholly known ({@link StreamOpenCalls}). Unset, it stores into every object of a
     * serializable class that its object variable holds, one made by a plain {@code new} too, and marks nothing.
     */
    static final String SERIAL_FILLS_CREATED_OPTION = "serial-fills-created";

    /**
     * The analysis option (an option of the run, taken out and part of the key like {@value #CONTEXT_CLASSES_OPTION}) of
     * {@link VarHandlePlugin}'s deferral of the coarse accesses inside encapsulated JDK members, under premise
     * varhandle-linkage-only: "No code calls the access methods of java.lang.invoke.VarHandleReferences$FieldInstanceReadOnly,
     * $FieldInstanceReadWrite, $FieldStaticReadOnly, $FieldStaticReadWrite or $Array by core reflection (Method.invoke)
     * or through a MethodHandle from a lookup outside java.lang.invoke; they run only through the JVM's VarHandle
     * linkage (VarForm member names invoked by linkToStatic), which the analysis models at the VarHandle call site."
     * {@code true} makes a reflective call edge ({@code Method#invoke}) into such an access method, and a JDK call of
     * {@code setAccessible} its {@code Method} reached, turn none of its deferred accesses active
     * ({@link VarHandleReferencesDoor}); the option stands down, as if unset, unless its pins hold. Unset, such an edge
     * after a JDK {@code setAccessible} turns them active.
     */
    static final String VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION = "varhandle-references-linkage-only";

    /**
     * The run's own options of {@link VarHandlePlugin}'s {@code Unsafe} rules and of its JDK-caller test, each
     * {@code true} or unset.
     */
    static final List<String> UNSAFE_RULE_OPTIONS = List.of(
            UNSAFE_COMPARE_LOADS_OPTION,
            UNSAFE_ARRAY_ELEMENTS_OPTION,
            UNSAFE_SUN_MISC_OFFSETS_OPTION,
            UNSAFE_UPDATER_FIELDS_OPTION,
            UNSAFE_UNMODELLED_AT_SITE_OPTION,
            UNSAFE_OFFSET_UNIVERSE_OPTION,
            UNSAFE_UNIVERSE_TYPED_SUMMARIES_OPTION,
            JDK_CALLER_BY_ORIGIN_OPTION,
            UNSAFE_SKIP_NONFUNCTIONAL_ARRAYS_OPTION,
            SERIAL_FIELDS_CLOSURE_OPTION,
            SERIAL_STORES_DESERIALIZABLE_OPTION,
            SERIAL_FILLS_CREATED_OPTION,
            VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION);

    /** System property: the {@code Unsafe} rule options the running analysis sets, separated by {@code |}. */
    static final String UNSAFE_RULES = "mccallgraphs.unsafeRules";

    /** System property: the classes whose {@code instanceof} tests the run folds, separated by {@code |}. */
    static final String INSTANCELESS = "mccallgraphs.instanceless";

    /** System property: the client jar before {@link ClientSideFold}, empty unless the run folds {@code instanceof}. */
    static final String UNFOLDED_CLIENT = "mccallgraphs.unfoldedClient";

    /** System property: the key lines, separated by LF. */
    static final String KEY = "mccallgraphs.key";

    /** System property: the probe profile's server getter, empty if it names none. */
    static final String SERVER_GETTER = "mccallgraphs.serverGetter";

    /** System property of the JVM: the time limit of a probe run in seconds; unset for a run that writes the graph. */
    static final String PROBE_SECONDS = "mccallgraphs.probeSeconds";

    /** System property: the analysis's time limit in seconds, {@link #NO_TIME_LIMIT} unless the run is a probe. */
    static final String TIME_LIMIT = "mccallgraphs.timeLimit";

    /** The time limit of a run that writes the graph: none, the analysis's own default. */
    static final int NO_TIME_LIMIT = -1;

    /** The directory under the scratch directory that a probe names as the analysis's output instead of the graph's. */
    static final String PROBE_DIRECTORY = "probe";

    /**
     * System property of the JVM: the solved export the {@code replay} mode reads; unset, the export beside the call
     * graph directory.
     */
    static final String EXPORT = "mccallgraphs.export";

    /** The mode that writes the graph from a solved export without the analysis. */
    private static final String REPLAY = "replay";

    /** The canonical option under which the solver processes the bodies of application methods only. */
    private static final String ONLY_APP_TRUE = "only-app:true";

    /** The canonical option under which the solver processes the bodies of every method. */
    private static final String ONLY_APP_FALSE = "only-app:false";

    /** System property: the analysed library prefixes of {@link LibraryScopePlugin}, separated by {@code |}. */
    static final String ANALYSED_LIBRARIES = "mccallgraphs.analysedLibraries";

    private static final String LIBRARY_SCOPE_PLUGIN = LibraryScopePlugin.class.getName();

    private static final System.Logger LOG = System.getLogger(CallGraphRun.class.getName());
    private static final String DUMP_PLUGIN = CallGraphDump.class.getName();
    private static final String ENTRIES_PLUGIN = CallGraphEntries.class.getName();
    private static final String NO_SERVER_PLUGIN = NoServerPlugin.class.getName();
    private static final String PLUGINS = "plugins";
    private static final String VERIFY = "verify";
    private static final int FIXED_ARGUMENTS = 12;

    private CallGraphRun() {}

    /**
     * Runs, checks or verifies.
     *
     * @param arguments as the class comment describes
     * @throws IOException if an input cannot be read or the graph cannot be written
     */
    public static void main(final String[] arguments) throws IOException {
        if (!UtcZone.isSet()) {
            throw new IllegalStateException("the analysis must be started with " + UtcZone.ARGUMENT);
        }
        if (arguments.length > 0 && VERIFY.equals(arguments[0])) {
            verify(arguments);
            return;
        }
        final OptionalInt probe = requireMode(arguments);
        refuseVerifiedSummaries();
        TaiePatchedClasses.verify(CallGraphRun.class.getClassLoader());
        final Path out = Path.of(arguments[1]);
        final Path client = Path.of(arguments[3]);
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of(arguments[5]), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final String main = required(profile, "main");
        final List<String> entries = profileEntries(profile, System.getProperty(RELEASE, ""));
        final String options = required(profile, "options");
        final List<String> rootLines = lines(Path.of(arguments[7]));
        final String carriedFrom = carriedFrom(rootLines);
        final List<String> roots = carriedFrom.isEmpty() ? rootLines : rootLines.subList(1, rootLines.size());
        final List<String> scopes = lines(Path.of(arguments[8]));
        final String serverGetter = readGetter(Path.of(arguments[9]), "server getter");
        final String clientSideGetter = readGetter(Path.of(arguments[10]), "client-side getter");
        final int clientJava = clientJava(arguments[11]);
        final List<CallGraphKey.Library> libraries = new ArrayList<>();
        final List<CallGraphKey.Library> analysis = new ArrayList<>();
        addLibraries(arguments, libraries, analysis);
        final List<String> computed = CallGraphKey.compute(new CallGraphKey.Inputs(
                client,
                HandReadTables.release(),
                libraries,
                AnalysedJdk.version(),
                AnalysedJdk.directory(),
                analysis,
                Path.of(arguments[4]),
                libraryData(),
                options,
                main,
                entries,
                roots,
                scopes));
        final List<String> key = withUnifiedSummaries(withRootsCarriedFrom(
                withClientSideGetter(
                        withServerGetter(
                                withPremises(withClientJava(computed, clientJava), options), options, serverGetter),
                        clientSideGetter),
                carriedFrom));
        if (REPLAY.equals(arguments[0])) {
            // The replay rebuilds the world the solve analysed: under the client-side premise that is the folded
            // client, so the fingerprints and bytecode indices of the export match.
            final Jars jars = Jars.of(client, libraries, clientJava, Path.of(arguments[2]));
            final String analysed = jars.analysedOptions(options, libraries, Path.of(arguments[2]), clientSideGetter);
            replay(
                    out,
                    replayedExport(out),
                    Path.of(arguments[2]),
                    folded(
                            jars.client(),
                            Path.of(arguments[2]),
                            jars.libraries(),
                            analysed,
                            serverGetter,
                            clientSideGetter),
                    jars.libraries(),
                    main,
                    entries,
                    roots,
                    analysed,
                    key);
        } else if ("check".equals(arguments[0])) {
            CallGraphKey.requireCurrent(out, key, arguments[6]);
            LOG.log(System.Logger.Level.INFO, "call graph {0} is current", out.getFileName());
        } else if (probe.isPresent()) {
            final Jars jars = Jars.of(client, libraries, clientJava, Path.of(arguments[2]));
            probe(
                    out,
                    Path.of(arguments[2]),
                    jars.client(),
                    jars.libraries(),
                    main,
                    entries,
                    roots,
                    scopes,
                    jars.analysedOptions(options, libraries, Path.of(arguments[2]), clientSideGetter),
                    serverGetter,
                    clientSideGetter,
                    key,
                    probe.getAsInt());
        } else if (!needsSolve(out, key)) {
            LOG.log(System.Logger.Level.INFO, "the analysis of call graph {0} does not run", out.getFileName());
        } else {
            final Jars jars = Jars.of(client, libraries, clientJava, Path.of(arguments[2]));
            solve(
                    out,
                    Path.of(arguments[2]),
                    jars.client(),
                    jars.libraries(),
                    main,
                    entries,
                    roots,
                    scopes,
                    jars.analysedOptions(options, libraries, Path.of(arguments[2]), clientSideGetter),
                    serverGetter,
                    clientSideGetter,
                    key);
        }
    }

    /**
     * Whether a run must solve: not when the graph is current, and not when a solve under this key already wrote the
     * graph under its pending key, which only waits for the {@code verify} mode (a stale or broken export behind it is
     * refused there, which removes the pending key, so the next run solves).
     */
    private static boolean needsSolve(final Path out, final List<String> key) throws IOException {
        if (CallGraphKey.isCurrent(out, key)) {
            LOG.log(System.Logger.Level.INFO, "call graph {0} is current", out.getFileName());
            return false;
        }
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        if (Files.isRegularFile(pending)
                && Files.readAllLines(pending, StandardCharsets.UTF_8).equals(key)) {
            LOG.log(
                    System.Logger.Level.INFO,
                    "call graph {0} is solved under its key and waits for the verify step",
                    out.getFileName());
            return false;
        }
        return true;
    }

    /**
     * The {@code verify} mode, run in a JVM of its own after the analysis's JVM exited: verifies the export of a graph
     * the analysis wrote under a pending key ({@link #verifyExport}), and does nothing when the directory holds no
     * pending key (the key was current, so the analysis did not run).
     *
     * @param arguments {@code verify out}
     * @throws IllegalArgumentException if the arguments are not {@code verify out}, or the run is a probe
     * @throws IllegalStateException if the export is refused
     * @throws IOException if the verified key cannot be moved into place
     */
    static void verify(final String[] arguments) throws IOException {
        if (arguments.length != 2) {
            throw new IllegalArgumentException("usage: CallGraphRun verify out");
        }
        if (System.getProperty(PROBE_SECONDS) != null) {
            throw new IllegalArgumentException(
                    "a probe writes no solved export; " + PROBE_SECONDS + " is set for verify");
        }
        final Path out = Path.of(arguments[1]);
        if (!Files.exists(out.resolve(CallGraphWriter.PENDING_KEY))) {
            LOG.log(
                    System.Logger.Level.INFO,
                    "call graph {0} has no pending key; nothing to verify",
                    out.getFileName());
            return;
        }
        verifyExport(out);
        LOG.log(
                System.Logger.Level.INFO,
                "solved export of call graph {0} verified; the graph is current",
                out.getFileName());
    }

    /**
     * Reads back the solved export an analysis wrote beside a call graph directory, in the {@code verify} mode's
     * JVM after the solve's JVM exited (or after the solve in the same JVM through {@link #analyse})
     * ({@link SolvedGraphFile#verify}) and checked to be the export of the graph's key, and only then makes the graph
     * current: the analysis writes the key as
     * {@link CallGraphWriter#PENDING_KEY}, and this moves it to {@link CallGraphWriter#KEY} as its last step. A run
     * stopped before that step leaves no key, so the next run analyses again. On any failure the pending key is
     * removed and the export is moved to a sibling {@code .refused} directory, replacing an earlier one, so that no
     * later stage reads it under the export's name.
     *
     * @param out the version's call graph directory
     * @throws IllegalStateException if the analysis wrote no pending key, or the export is refused, cannot be read or
     *     holds another key than the pending one
     * @throws IOException if the verified key cannot be moved into place
     */
    static void verifyExport(final Path out) throws IOException {
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        if (!Files.isRegularFile(pending)) {
            throw new IllegalStateException(
                    "the analysis finished without writing the call graph " + out.getFileName());
        }
        final Path export = exportOf(out);
        try {
            final List<String> key = Files.readAllLines(pending, StandardCharsets.UTF_8);
            final List<String> exported =
                    SolvedGraphFile.verify(export).header().key();
            if (!exported.equals(key)) {
                throw new IllegalStateException(
                        "the solved export holds the key " + exported + ", not the call graph's " + key);
            }
        } catch (final IOException | RuntimeException e) {
            final Path refused = refused(export);
            final IllegalStateException refusal = new IllegalStateException(
                    "the solved export was refused; the call graph's key is removed and the export moved to " + refused,
                    e);
            try {
                Files.deleteIfExists(pending);
                refuse(export);
            } catch (final IOException cleanup) {
                refusal.addSuppressed(cleanup);
            }
            throw refusal;
        }
        Files.move(pending, out.resolve(CallGraphWriter.KEY), StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Requires the arguments of {@code run}, {@code check} or {@code replay}, and a probe time limit only for
     * {@code run}.
     *
     * @return the probe's time limit, empty for a run that is no probe
     * @throws IllegalArgumentException if the arguments have no such mode or a probe is set for another mode
     */
    private static OptionalInt requireMode(final String[] arguments) {
        if (arguments.length < FIXED_ARGUMENTS
                || !List.of("run", "check", REPLAY).contains(arguments[0])) {
            throw new IllegalArgumentException("usage: CallGraphRun run|check|replay out work client plugin "
                    + "profile command roots scopes serverGetter clientSideGetter clientJava "
                    + "[lib|coordinate|jar ...] [taie|coordinate|jar ...]");
        }
        final OptionalInt probe = probeSeconds(System.getProperty(PROBE_SECONDS));
        if (probe.isPresent() && !"run".equals(arguments[0])) {
            throw new IllegalArgumentException(
                    "a probe only runs the analysis; " + PROBE_SECONDS + " is set for " + arguments[0]);
        }
        return probe;
    }

    /** The export the {@code replay} mode reads: the one {@value #EXPORT} names, else the one beside the graph. */
    private static Path replayedExport(final Path out) {
        final String export = System.getProperty(EXPORT);
        return export == null ? exportOf(out) : Path.of(export);
    }

    /** The solved export a solve writes beside a call graph directory. */
    static Path exportOf(final Path out) {
        return out.resolveSibling(out.getFileName() + SolvedFormat.DIRECTORY_SUFFIX);
    }

    /** The directory a refused export is moved to. */
    static Path refused(final Path export) {
        return export.resolveSibling(export.getFileName() + ".refused");
    }

    /** Moves an export, if it exists, to the directory of a refused one, replacing an earlier one. */
    static void refuse(final Path export) throws IOException {
        final Path refused = refused(export);
        SolvedGraphFile.deleteFlat(refused);
        if (Files.exists(export)) {
            Files.move(export, refused);
        }
    }

    /**
     * The {@code replay} mode: writes a call graph directory from a solved export, in a JVM that builds the world the
     * solve analysed (the same client, libraries, main class and options) and never runs the pointer analysis. The
     * export is verified ({@link SolvedGraphFile#verify}), its ids resolved and its IR fingerprints checked against the
     * world ({@link CallGraphReplay}), and the graph built by the code the solve's dump runs ({@link SolvedGraphDump}),
     * so the text equals the text a solve under the same sources writes. The export must have been solved from the
     * same inputs and solve side sources ({@link #replayKey}); the graph is written under the current key, as its
     * current key at once, since the export is verified before anything is written.
     *
     * @param out the version's call graph directory, replaced
     * @param export the solved export
     * @param work a scratch directory for the world builder's own output
     * @param client the client jar
     * @param libraries the library jars
     * @param main the main class, by its binary name
     * @param entries the further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys
     * @param options the analysis options as for {@link #analyse}
     * @param key the key lines the inputs give now
     * @throws IllegalArgumentException if the options set a time limit
     * @throws IllegalStateException if the export is refused: unreadable, solved from other inputs, or of another world
     * @throws IOException if the export or the client jar cannot be read or the graph cannot be written
     */
    static void replay(
            final Path out,
            final Path export,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final String options,
            final List<String> key)
            throws IOException {
        final String canonical = CallGraphKey.canonicalOptions(options);
        ProfilePaths.requireResolved(canonical);
        contextClassesOption(canonical);
        libraryCallbacksOption(canonical);
        final List<String> plugins = plugins(canonical);
        final SolvedGraph graph = SolvedGraphFile.verify(export);
        final List<String> graphKey = replayKey(graph.header().key(), key);
        pascal.taie.Main.buildWorld(taieArguments(client, libraries, main, work, "pta=" + taieOptions(canonical))
                .toArray(new String[0]));
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final CallGraphReplay replay = CallGraphReplay.resolve(graph, hierarchy);
        final SolvedGraphDump.Run run = new SolvedGraphDump.Run(
                client,
                ClientClasses.of(client),
                entries,
                roots,
                List.of(canonical.split(";", -1)).contains(ONLY_APP_TRUE),
                analysedLibraries(canonical),
                plugins.contains(NO_SERVER_PLUGIN));
        SolvedGraphDump.writer(graph, replay, hierarchy, run).write(out, graphKey);
        LOG.log(System.Logger.Level.INFO, "call graph {0} written from the solved export {1}", out, export);
    }

    /**
     * Builds the world that a solve of these inputs analyses, without the analysis. Its main method is not set: the key
     * of a graph does not name it.
     *
     * @param client the client jar
     * @param libraries the library jars, in the order of the class path
     * @param clientJava the feature number of the client's Java release
     * @param options the options as the key has them, with placeholders
     * @param serverGetter the server getter as a method key, empty if there is none
     * @param clientSideGetter the client-side getter as a method key, empty if there is none
     * @param work the folder for the copies of the jars and the analysis's own output
     * @throws IOException if a jar cannot be read or copied
     */
    static void world(
            final Path client,
            final List<CallGraphKey.Library> libraries,
            final int clientJava,
            final String options,
            final String serverGetter,
            final String clientSideGetter,
            final Path work)
            throws IOException {
        final Jars jars = Jars.of(client, libraries, clientJava, work);
        final String analysed = jars.analysedOptions(options, libraries, work, clientSideGetter);
        final Path folded = folded(jars.client(), work, jars.libraries(), analysed, serverGetter, clientSideGetter);
        final String canonical = CallGraphKey.canonicalOptions(analysed);
        ProfilePaths.requireResolved(canonical);
        pascal.taie.Main.buildWorld(taieArguments(folded, jars.libraries(), "", work, "pta=" + taieOptions(canonical))
                .toArray(new String[0]));
    }

    /**
     * The key a replayed graph is written under, after checking that the export was solved from the inputs the key
     * names now: every line but the digests of the dump and the text side and the format must be equal. The format and
     * those digests ({@code dump-plugin}, {@code text-plugin}, {@link CallGraphKey#TEXT_CLASSES}) name code that only
     * writes the text, which the replay runs as it is now. The solve side's digest ({@code solve-plugin}) must be equal
     * too: it names the code of the solve the export holds, and the text side's code also reads solve side classes
     * (the text helpers, the replay's id resolution), so a replay under other solve side sources could write another
     * text under a key equal to the solve's. The graph is therefore written under the current key exactly.
     *
     * @param exported the export's key lines
     * @param current the key lines the inputs give now
     * @return the current key
     * @throws IllegalStateException if the export was solved from other inputs or under other solve side sources
     */
    static List<String> replayKey(final List<String> exported, final List<String> current) {
        final List<String> exportedInputs = solveInputs(exported);
        final List<String> currentInputs = solveInputs(current);
        if (!exportedInputs.equals(currentInputs)) {
            throw new IllegalStateException(
                    "the solved export was solved from other inputs: " + exportedInputs + ", not " + currentInputs);
        }
        return List.copyOf(current);
    }

    /** The key lines that name a solve's inputs: all but the digests of the dump and the text side and the format. */
    private static List<String> solveInputs(final List<String> key) {
        return key.stream()
                .filter(line -> !line.startsWith("dump-plugin ")
                        && !line.startsWith("text-plugin ")
                        && !line.startsWith("format "))
                .toList();
    }

    /**
     * Adds the arguments after the fixed ones, each {@code lib|coordinate|jar} or {@code taie|coordinate|jar}, to the
     * client's libraries or to the analysis's own jars.
     *
     * @throws IllegalArgumentException if an argument has neither form
     */
    private static void addLibraries(
            final String[] arguments,
            final List<CallGraphKey.Library> libraries,
            final List<CallGraphKey.Library> analysis) {
        for (int index = FIXED_ARGUMENTS; index < arguments.length; index++) {
            final String[] parts = arguments[index].split("\\|", 3);
            if (parts.length != 3
                    || parts[1].isEmpty()
                    || !List.of("lib", "taie").contains(parts[0])) {
                throw new IllegalArgumentException(
                        "not a lib|coordinate|jar or taie|coordinate|jar: " + arguments[index]);
            }
            ("lib".equals(parts[0]) ? libraries : analysis).add(new CallGraphKey.Library(parts[1], Path.of(parts[2])));
        }
    }

    /**
     * The key with a line {@code <name> taken} per premise that {@link VarHandlePlugin} takes without an option
     * ({@link VarHandlePlugin#PREMISES}), when the options run it: a row that names such a premise can then be checked
     * against the key, as one that names an option can.
     */
    private static List<String> withPremises(final List<String> key, final String options) {
        if (!pluginNames(CallGraphKey.canonicalOptions(options)).contains(VarHandlePlugin.class.getName())) {
            return key;
        }
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.addAll(key);
        VarHandlePlugin.PREMISES.forEach(name -> lines.add(name + " taken"));
        return List.copyOf(lines);
    }

    /**
     * The key with the server getter as a line {@code server-getter <key>} when the options run {@link NoServerPlugin}
     * (the getter then decides which allocations the graph leaves out); otherwise the key as computed.
     */
    private static List<String> withServerGetter(
            final List<String> key, final String options, final String serverGetter) {
        if (!pluginNames(CallGraphKey.canonicalOptions(options)).contains(NO_SERVER_PLUGIN)) {
            return key;
        }
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.addAll(key);
        lines.add(SERVER_GETTER_LINE + " " + serverGetter);
        return List.copyOf(lines);
    }

    /**
     * The key with the client-side getter as a line {@code client-side-getter <key>} when the profile names one: the
     * analysis then reads the client with the getter's tests folded ({@link ClientSideFold}); otherwise the key as is.
     */
    private static List<String> withClientSideGetter(final List<String> key, final String clientSideGetter) {
        if (clientSideGetter.isBlank()) {
            return key;
        }
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.addAll(key);
        lines.add(CLIENT_SIDE_GETTER_LINE + " " + clientSideGetter);
        return List.copyOf(lines);
    }

    /**
     * The key with the client's Java release as a line {@code client-java <feature>}: it decides which versions of a
     * multi-release jar's classes the analysis reads ({@link MultiReleaseJars}).
     */
    private static List<String> withClientJava(final List<String> key, final int clientJava) {
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.addAll(key);
        lines.add("client-java " + clientJava);
        return List.copyOf(lines);
    }

    /**
     * Refuses the mode {@code verify} of {@link UnifiedSummaries}, whose checks and counters are for tests, before
     * anything is read or analysed.
     *
     * @throws IllegalArgumentException if the system property asks for it, or names no mode
     */
    private static void refuseVerifiedSummaries() {
        if (UnifiedSummaries.mode().equals(UnifiedSummaries.VERIFY)) {
            throw new IllegalArgumentException(
                    UnifiedSummaries.PROPERTY + "=verify is for tests only; a run on a client takes off or on");
        }
    }

    /**
     * The key with a line {@code unified-summaries <mode>} when the run shares the summaries of coarse accesses
     * ({@link UnifiedSummaries}), so that a graph of one mode never stands in for one of another; otherwise the key as
     * is.
     *
     * @throws IllegalArgumentException if the system property names no mode
     */
    private static List<String> withUnifiedSummaries(final List<String> key) {
        final String mode = UnifiedSummaries.mode();
        if (mode.equals(UnifiedSummaries.OFF)) {
            return key;
        }
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.addAll(key);
        lines.add("unified-summaries " + mode);
        return List.copyOf(lines);
    }

    /**
     * The feature number of the client's Java release.
     *
     * @throws IllegalArgumentException if the argument is no positive number
     * @throws IllegalStateException if the analysed JDK, this JVM's, is of another release, whose class library the
     *     client does not run on
     */
    private static int clientJava(final String argument) throws IOException {
        final int release;
        try {
            release = Integer.parseInt(argument);
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("not the feature number of the client's Java: " + argument, e);
        }
        if (release < 1) {
            throw new IllegalArgumentException("not the feature number of the client's Java: " + argument);
        }
        if (release != AnalysedJdk.feature()) {
            throw new IllegalStateException("the client's Java is " + release + ", the analysed JDK, "
                    + AnalysedJdk.directory() + ", is Java " + AnalysedJdk.feature());
        }
        return release;
    }

    /**
     * The jars the analysis reads: the client and its libraries as the client's Java reads them.
     *
     * @param client the client jar
     * @param libraries the library jars
     */
    record Jars(Path client, List<Path> libraries) {

        private static Jars of(
                final Path client, final List<CallGraphKey.Library> libraries, final int clientJava, final Path work)
                throws IOException {
            final List<Path> jars = new ArrayList<>();
            jars.add(client);
            libraries.forEach(library -> jars.add(library.jar()));
            final List<Path> views = MultiReleaseJars.views(jars, clientJava, work);
            return new Jars(views.get(0), views.subList(1, views.size()));
        }

        /**
         * The options with their placeholders resolved ({@link ProfilePaths}) to the jars the analysis reads: the
         * client as {@link #folded} gives it and each library's view.
         *
         * @param options the options of the profile
         * @param coordinates the libraries in the order of {@link #libraries}, for their coordinates
         * @param work the scratch directory
         * @param clientSideGetter the probe profile's client-side getter, empty if it names none
         */
        String analysedOptions(
                final String options,
                final List<CallGraphKey.Library> coordinates,
                final Path work,
                final String clientSideGetter) {
            final List<ProfilePaths.Jar> jars = new ArrayList<>();
            for (int index = 0; index < coordinates.size(); index++) {
                jars.add(new ProfilePaths.Jar(
                        coordinates.get(index).coordinate(),
                        this.libraries.get(index).toString()));
            }
            return ProfilePaths.resolve(
                    options,
                    analysedClient(this.client, work, clientSideGetter).toString(),
                    jars,
                    Optional.ofNullable(libraryData()).map(Path::toString).orElse(null));
        }
    }

    /**
     * The path the analysis reads the client from: the client itself without a client-side getter, else its folded
     * copy in the scratch directory ({@link #folded}).
     */
    static Path analysedClient(final Path client, final Path work, final String clientSideGetter) {
        return clientSideGetter.isBlank() ? client : work.resolve(ClientSideFold.JAR);
    }

    /**
     * The further entry methods of a profile: those of {@code entries} and, for the release the run is for, those of
     * {@code entries.<release>} (method keys separated by white space); a profile with release lines needs the release.
     *
     * @param profile the profile
     * @param release the release the run is for, empty when the build names none
     * @return the entries
     * @throws IllegalArgumentException if the profile has release lines but no release is named
     */
    static List<String> profileEntries(final Properties profile, final String release) {
        final boolean releaseLines =
                profile.stringPropertyNames().stream().anyMatch(name -> name.startsWith(ENTRIES_OF_RELEASE));
        if (releaseLines && release.isEmpty()) {
            throw new IllegalArgumentException(
                    "the profile names entries per release, but the run names no release (" + RELEASE + ")");
        }
        final List<String> entries = new ArrayList<>();
        for (final String name : List.of("entries", ENTRIES_OF_RELEASE + release)) {
            Arrays.stream(profile.getProperty(name, "").strip().split("\\s+"))
                    .filter(entry -> !entry.isEmpty())
                    .forEach(entries::add);
        }
        return List.copyOf(entries);
    }

    /** The getter a file names on its one line, empty for an empty file; fails on more than one line. */
    private static String readGetter(final Path file, final String what) throws IOException {
        final List<String> getters = lines(file);
        if (getters.size() > 1) {
            throw new IllegalArgumentException("the " + what + " file names more than one getter: " + getters);
        }
        return getters.isEmpty() ? "" : getters.get(0);
    }

    /**
     * The release a roots file's roots are carried forward from ({@code FingerprintRoots}, for a release without a
     * manifest of its own, or a partly ported one): its first line {@value CarriedRoots#CARRIED_FROM}{@code <release>}; empty when the roots
     * come from the release's own manifest.
     *
     * @throws IllegalArgumentException if a later line is such a line, or the first names no release
     */
    private static String carriedFrom(final List<String> rootLines) {
        for (int index = 1; index < rootLines.size(); index++) {
            if (rootLines.get(index).startsWith(CarriedRoots.CARRIED_FROM)) {
                throw new IllegalArgumentException("only the first line of the roots file may name the release its "
                        + "roots are carried forward from: " + rootLines.get(index));
            }
        }
        if (rootLines.isEmpty() || !rootLines.get(0).startsWith(CarriedRoots.CARRIED_FROM)) {
            return "";
        }
        final String release =
                rootLines.get(0).substring(CarriedRoots.CARRIED_FROM.length()).strip();
        if (release.isEmpty()) {
            throw new IllegalArgumentException(
                    "the roots file names no release after " + CarriedRoots.CARRIED_FROM.strip());
        }
        return release;
    }

    /**
     * The key with a line {@code roots-carried-from <release>} when the roots are carried forward from another
     * release's manifest, so that such a graph never stands in for one of the release's own roots; otherwise the key
     * as is.
     */
    private static List<String> withRootsCarriedFrom(final List<String> key, final String carriedFrom) {
        if (carriedFrom.isEmpty()) {
            return key;
        }
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.addAll(key);
        lines.add("roots-carried-from " + carriedFrom);
        return List.copyOf(lines);
    }

    /** The non-blank lines of a file, stripped. */
    private static List<String> lines(final Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .toList();
    }

    /**
     * Runs the analysis on a client and writes its call graph with the key.
     *
     * @param out the version's call graph directory
     * @param work a scratch directory for the analysis's own output
     * @param client the client jar
     * @param libraries the library jars
     * @param main the main class, by its binary name
     * @param entries the further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys: entries too; one the client declares no concrete method for
     *     fails the analysis
     * @param scopes the fingerprint scopes, as internal name prefixes: where {@code cs:k-scopeHybrid} gives contexts
     * @param options the analysis options, which must run {@link CallGraphDump} (and {@link CallGraphEntries} when
     *     there are entries or roots) and set no time limit
     * @param key the key lines
     * @throws IllegalArgumentException if the options set a time limit or do not run the plugins
     * @throws IllegalStateException if the analysis finished without writing the graph with this key, or the client
     *     declares no concrete method for an entry or a root
     * @throws IOException if the written key cannot be read
     */
    public static void analyse(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final List<String> key)
            throws IOException {
        analyse(out, work, client, libraries, main, entries, roots, scopes, options, "", key);
    }

    /**
     * Runs the analysis on a client and writes its call graph with the key, with the probe profile's server getter.
     *
     * @param out the version's call graph directory
     * @param work a scratch directory for the analysis's own output
     * @param client the client jar
     * @param libraries the library jars
     * @param main the main class, by its binary name
     * @param entries the further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys: entries too; one the client declares no concrete method for
     *     fails the analysis
     * @param scopes the fingerprint scopes, as internal name prefixes: where {@code cs:k-scopeHybrid} gives contexts
     * @param options the analysis options, which must run {@link CallGraphDump} (and {@link CallGraphEntries} when
     *     there are entries or roots) and set no time limit
     * @param serverGetter the probe profile's server getter as a method key, empty if it names none; required when the
     *     options run {@link NoServerPlugin}
     * @param key the key lines
     * @throws IllegalArgumentException if the options set a time limit, do not run the plugins, or run
     *     {@link NoServerPlugin} without a server getter
     * @throws IllegalStateException if the analysis finished without writing the graph with this key, or the client
     *     declares no concrete method for an entry or a root
     * @throws IOException if the written key cannot be read
     */
    public static void analyse(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final List<String> key)
            throws IOException {
        analyse(out, work, client, libraries, main, entries, roots, scopes, options, serverGetter, "", key);
    }

    /**
     * Runs the analysis on a client and writes its call graph with the key, with the probe profile's server getter and
     * client-side getter.
     *
     * @param out the version's call graph directory
     * @param work a scratch directory for the analysis's own output; it also holds the folded client
     * @param client the client jar
     * @param libraries the library jars
     * @param main the main class, by its binary name
     * @param entries the further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys: entries too, left out where the client declares none
     * @param scopes the fingerprint scopes, as internal name prefixes: where {@code cs:k-scopeHybrid} gives contexts
     * @param options the analysis options as for the overload with the server getter
     * @param serverGetter the probe profile's server getter as a method key, empty if it names none
     * @param clientSideGetter the probe profile's client-side getter as a method key, empty if it names none; when it
     *     names one, the analysis reads the client with the getter's tests folded ({@link ClientSideFold})
     * @param key the key lines
     * @throws IllegalArgumentException as the overload with the server getter, or if the client-side getter is no
     *     boolean method key
     * @throws IllegalStateException if the analysis finished without writing the graph with this key
     * @throws IOException if the client cannot be folded or the written key cannot be read
     */
    public static void analyse(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final String clientSideGetter,
            final List<String> key)
            throws IOException {
        solve(out, work, client, libraries, main, entries, roots, scopes, options, serverGetter, clientSideGetter, key);
        verifyExport(out);
    }

    /**
     * Runs the analysis on a client and writes its call graph under the pending key, with its solved export, as
     * {@link #analyse} does, but does not verify the export: the {@code verify} mode does, in a JVM of its own, so the
     * graph stays not current until then.
     *
     * @param out the version's call graph directory
     * @param work a scratch directory for the analysis's own output
     * @param client the client jar
     * @param libraries the library jars
     * @param main the main class, by its binary name
     * @param entries the further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys
     * @param scopes the fingerprint scopes, as internal name prefixes
     * @param options the analysis options as for {@link #analyse}
     * @param serverGetter the probe profile's server getter as a method key, empty if it names none
     * @param clientSideGetter the probe profile's client-side getter as a method key, empty if it names none
     * @param key the key lines
     * @throws IllegalArgumentException as {@link #analyse}
     * @throws IllegalStateException if the analysis finished without writing the graph under this pending key
     * @throws IOException if the client cannot be folded or the written pending key cannot be read
     */
    static void solve(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final String clientSideGetter,
            final List<String> key)
            throws IOException {
        run(
                out,
                work,
                folded(client, work, libraries, options, serverGetter, clientSideGetter),
                libraries,
                main,
                entries,
                roots,
                scopes,
                options,
                serverGetter,
                key,
                NO_TIME_LIMIT);
    }

    /**
     * The client the analysis reads: the client itself without a client-side getter, else its copy in the scratch
     * directory with the getter's tests folded ({@link ClientSideFold}), and under {@value #INSTANCE_OF_FOLD_OPTION}
     * the {@code instanceof} tests of the classes without an instance.
     *
     * @throws IllegalArgumentException if the options name {@value #INSTANCE_OF_FOLD_OPTION} without
     *     {@link NoServerPlugin} or without one of the getters, or {@value #INSTANCELESS_TYPES_OPTION} without
     *     {@value #INSTANCE_OF_FOLD_OPTION}
     */
    static Path folded(
            final Path client,
            final Path work,
            final List<Path> libraries,
            final String options,
            final String serverGetter,
            final String clientSideGetter)
            throws IOException {
        final String canonical = CallGraphKey.canonicalOptions(options);
        final List<String> types = instancelessTypes(canonical);
        Set<String> instanceless = Set.of();
        if (!instanceOfFold(canonical).isEmpty()) {
            if (!pluginNames(canonical).contains(NO_SERVER_PLUGIN)
                    || serverGetter.isBlank()
                    || clientSideGetter.isBlank()) {
                throw new IllegalArgumentException("the option " + INSTANCE_OF_FOLD_OPTION + " needs the plugin "
                        + NO_SERVER_PLUGIN + ", a server getter and a client-side getter");
            }
            instanceless = InstancelessClasses.of(client, libraries, clientSideGetter, serverGetter, types);
        } else if (!types.isEmpty()) {
            throw new IllegalArgumentException(
                    "the option " + INSTANCELESS_TYPES_OPTION + " needs the option " + INSTANCE_OF_FOLD_OPTION);
        }
        System.setProperty(INSTANCELESS, String.join("|", instanceless));
        System.setProperty(UNFOLDED_CLIENT, instanceless.isEmpty() ? "" : client.toString());
        if (clientSideGetter.isBlank()) {
            return client;
        }
        final Path copy = analysedClient(client, work, clientSideGetter);
        final int folded = ClientSideFold.write(client, copy, clientSideGetter, instanceless);
        LOG.log(
                System.Logger.Level.INFO,
                "folded {0} tests of the client-side getter {1} into {2}",
                folded,
                clientSideGetter,
                copy);
        return copy;
    }

    /**
     * Runs the analysis as a probe: it stops after a time limit, its fixpoint then possibly partial, and writes neither
     * a call graph nor a solved export (also when it reached the fixpoint in time), so the cached graph in {@code out}
     * stays as it was and no export of the probe can be current. The analysis's own output goes to
     * {@value #PROBE_DIRECTORY} under the scratch directory.
     *
     * @param out the version's call graph directory, which the probe leaves as it is
     * @param work a scratch directory for the analysis's own output
     * @param client the client jar
     * @param libraries the library jars
     * @param main the main class, by its binary name
     * @param entries the further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys: entries too; one the client declares no concrete method for
     *     fails the probe
     * @param scopes the fingerprint scopes, as internal name prefixes: where {@code cs:k-scopeHybrid} gives contexts
     * @param options the analysis options as for {@link #analyse}; the probe adds the time limit
     * @param serverGetter the probe profile's server getter as a method key, empty if it names none
     * @param clientSideGetter the probe profile's client-side getter as a method key, empty if it names none
     * @param key the key lines of the run the probe stands for
     * @param seconds the time limit, positive
     * @throws IllegalArgumentException if the time limit is not positive, or as {@link #analyse}
     * @throws IllegalStateException if the probe left a call graph key behind
     * @throws IOException if the client cannot be folded or the probe's output cannot be read
     */
    static void probe(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final String clientSideGetter,
            final List<String> key,
            final int seconds)
            throws IOException {
        if (seconds < 1) {
            throw new IllegalArgumentException("a probe needs a positive time limit, not " + seconds);
        }
        run(
                out,
                work,
                folded(client, work, libraries, options, serverGetter, clientSideGetter),
                libraries,
                main,
                entries,
                roots,
                scopes,
                options,
                serverGetter,
                key,
                seconds);
    }

    /**
     * The time limit of a probe from the system property {@value #PROBE_SECONDS}: empty when it is unset.
     *
     * @param value the property's value, or null when it is unset
     * @return the positive count of seconds, or empty
     * @throws IllegalArgumentException if the value is not a positive count of seconds
     */
    static OptionalInt probeSeconds(final @Nullable String value) {
        if (value == null) {
            return OptionalInt.empty();
        }
        final int seconds;
        try {
            seconds = Integer.parseInt(value);
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException(
                    PROBE_SECONDS + " must be a positive count of seconds, not '" + value + "'", e);
        }
        if (seconds < 1) {
            throw new IllegalArgumentException(
                    PROBE_SECONDS + " must be a positive count of seconds, not '" + value + "'");
        }
        return OptionalInt.of(seconds);
    }

    /**
     * Runs the analysis: with {@link #NO_TIME_LIMIT} it writes the graph under the pending key and the solved export,
     * which it never reads back; otherwise as a probe that writes nothing.
     */
    private static void run(
            final Path out,
            final Path work,
            final Path client,
            final List<Path> libraries,
            final String main,
            final List<String> entries,
            final List<String> roots,
            final List<String> scopes,
            final String options,
            final String serverGetter,
            final List<String> key,
            final int timeLimit)
            throws IOException {
        final String canonical = CallGraphKey.canonicalOptions(options);
        ProfilePaths.requireResolved(canonical);
        requirePlugins(plugins(canonical), entries, roots, serverGetter);
        refuseUnreadOffsets(canonical, client, libraries);
        final boolean probing = timeLimit != NO_TIME_LIMIT;
        final Path target = probing ? work.resolve(PROBE_DIRECTORY) : out;
        System.setProperty(TIME_LIMIT, Integer.toString(timeLimit));
        System.setProperty(SERVER_GETTER, serverGetter);
        System.setProperty(OUTPUT, target.toString());
        System.setProperty(CLIENT, client.toString());
        System.setProperty(ENTRIES, String.join("|", entries));
        System.setProperty(ROOTS, String.join("|", roots));
        System.setProperty(SCOPES, String.join("|", scopes));
        System.setProperty(CONTEXT_CLASSES, String.join("|", contextClassesOption(canonical)));
        System.setProperty(LIBRARY_CALLBACKS, libraryCallbacksOption(canonical));
        System.setProperty(UNSAFE_RULES, String.join("|", unsafeRulesOption(canonical)));
        System.setProperty(KEY, String.join("\n", key));
        System.setProperty(ANALYSED_LIBRARIES, String.join("|", analysedLibraries(canonical)));
        final String taieOptions = taieOptions(canonical);
        final String analysed = probing ? taieOptions + ";time-limit:" + timeLimit : taieOptions;
        final Path taieOutput = probing ? target : work;
        runAnalysis(taieArguments(client, libraries, main, taieOutput, "pta=" + analysed));
        if (probing) {
            if (Files.exists(target.resolve(CallGraphWriter.KEY))
                    || Files.exists(target.resolve(CallGraphWriter.PENDING_KEY))) {
                throw new IllegalStateException("the probe left a call graph key in " + target);
            }
            LOG.log(
                    System.Logger.Level.INFO,
                    "probe of call graph {0} with a time limit of {1} s finished; no call graph written",
                    out.getFileName(),
                    timeLimit);
            return;
        }
        final Path pending = out.resolve(CallGraphWriter.PENDING_KEY);
        if (!Files.isRegularFile(pending)
                || !Files.readAllLines(pending, StandardCharsets.UTF_8).equals(key)) {
            throw new IllegalStateException(
                    "the analysis finished without writing the call graph " + out.getFileName() + " under its key");
        }
    }

    /**
     * The analysis's arguments: the client as the application, the libraries as its class path, the main class, the
     * output directory and the analysis with its options. The solve and the replay's world builder take the same, so
     * they build the same world. Without a main class the world has no main method, but the same classes.
     */
    private static List<String> taieArguments(
            final Path client,
            final List<Path> libraries,
            final String main,
            final Path output,
            final String analysis) {
        final List<String> taie = new ArrayList<>(List.of("-acp", client.toString()));
        taie.addAll(AnalysedJdk.arguments());
        if (!libraries.isEmpty()) {
            taie.add("-cp");
            taie.add(String.join(
                    File.pathSeparator, libraries.stream().map(Path::toString).toList()));
        }
        if (!main.isEmpty()) {
            taie.addAll(List.of("-m", main));
        }
        taie.addAll(List.of("--output-dir", output.toString(), "-a", analysis));
        return taie;
    }

    /**
     * Requires the plugins the run needs: always {@link CallGraphDump}, {@link CallGraphEntries} when the run names
     * entries or roots, and a server getter when the plugins include {@link NoServerPlugin}.
     *
     * @throws IllegalArgumentException if a required plugin or the server getter is missing
     */
    private static void requirePlugins(
            final List<String> plugins,
            final List<String> entries,
            final List<String> roots,
            final String serverGetter) {
        if (!plugins.contains(DUMP_PLUGIN)) {
            throw new IllegalArgumentException("the options do not run the plugin " + DUMP_PLUGIN);
        }
        if ((!entries.isEmpty() || !roots.isEmpty()) && !plugins.contains(ENTRIES_PLUGIN)) {
            throw new IllegalArgumentException(
                    "the run names entries or roots but the options do not run the plugin " + ENTRIES_PLUGIN);
        }
        if (plugins.contains(NO_SERVER_PLUGIN) && serverGetter.isBlank()) {
            throw new IllegalArgumentException(
                    "the options run the plugin " + NO_SERVER_PLUGIN + " but the profile names no server getter");
        }
    }

    /** The plugins of canonical options; fails on a time limit, which only a partial fixpoint would need. */
    private static List<String> plugins(final String canonical) {
        for (final String pair : canonical.split(";", -1)) {
            if (pair.startsWith("time-limit:")) {
                throw new IllegalArgumentException(
                        "the call graph needs the full fixpoint; the options set time-limit");
            }
        }
        return pluginNames(canonical);
    }

    /** The plugins of canonical options. */
    private static List<String> pluginNames(final String canonical) {
        final List<String> plugins = new ArrayList<>();
        for (final String pair : canonical.split(";", -1)) {
            if (pair.startsWith(PLUGINS + ":[") && pair.endsWith("]")) {
                for (final String plugin :
                        pair.substring(PLUGINS.length() + 2, pair.length() - 1).split(",", -1)) {
                    plugins.add(plugin.strip());
                }
            }
        }
        return plugins;
    }

    /**
     * The further context classes that canonical options name ({@value #CONTEXT_CLASSES_OPTION}), empty when they name
     * none.
     *
     * @param canonical the canonical options
     * @return the internal name prefixes, in the option's order
     * @throws IllegalArgumentException if the option's value is no list {@code [prefix,...]} of non-empty internal name
     *     prefixes
     */
    static List<String> contextClassesOption(final String canonical) {
        final String name = CONTEXT_CLASSES_OPTION + ":";
        for (final String pair : canonical.split(";", -1)) {
            if (pair.startsWith(name)) {
                if (Arrays.stream(canonical.split(";", -1))
                        .noneMatch(other -> other.startsWith("cs:") && other.endsWith("-scopeHybrid"))) {
                    throw new IllegalArgumentException("the option " + CONTEXT_CLASSES_OPTION
                            + " is read only by cs:k-scopeHybrid; under other contexts it would change the key alone");
                }
                return contextClassesValue(pair.substring(name.length()));
            }
        }
        return List.of();
    }

    /**
     * Runs the analysis. It logs into tai-e.log of its output directory and releases that file only at its normal end
     * ({@code LoggerConfigs.reconfigure}); a refused or failed analysis would keep the file open for the rest of the JVM,
     * which on Windows keeps the directory from being deleted or moved, so a failure releases it here. A failure of that
     * release is kept with the analysis's failure, which stays the one thrown.
     *
     * @param arguments the analysis's command line
     */
    private static void runAnalysis(final List<String> arguments) {
        try {
            pascal.taie.Main.main(arguments.toArray(new String[0]));
        } catch (final RuntimeException | Error e) {
            try {
                LoggerConfigs.reconfigure();
            } catch (final RuntimeException | Error reconfigure) {
                e.addSuppressed(reconfigure);
            }
            throw e;
        }
    }

    /**
     * The value canonical options give {@value #LIBRARY_CALLBACKS_OPTION}.
     *
     * @param canonical the canonical options
     * @return {@code true} or {@value #LIBRARY_CALLBACKS_CLIENT_SITES} when they set it, the empty text when they do
     *     not
     * @throws IllegalArgumentException if its value is neither, or the options do not select {@code cs:k-scopeHybrid},
     *     the only selector that reads it
     */
    static String libraryCallbacksOption(final String canonical) {
        final String name = LIBRARY_CALLBACKS_OPTION + ":";
        for (final String pair : canonical.split(";", -1)) {
            if (pair.startsWith(name)) {
                final String value = pair.substring(name.length());
                if (!value.equals("true") && !value.equals(LIBRARY_CALLBACKS_CLIENT_SITES)) {
                    throw new IllegalArgumentException("the option " + LIBRARY_CALLBACKS_OPTION
                            + " takes only the values true and " + LIBRARY_CALLBACKS_CLIENT_SITES + ", not " + pair);
                }
                if (Arrays.stream(canonical.split(";", -1))
                        .noneMatch(other -> other.startsWith("cs:") && other.endsWith("-scopeHybrid"))) {
                    throw new IllegalArgumentException("the option " + LIBRARY_CALLBACKS_OPTION
                            + " is read only by cs:k-scopeHybrid; under other contexts it would change the key alone");
                }
                return value;
            }
        }
        return "";
    }

    /**
     * The analysed library prefixes of canonical options: the values of {@code analysed-libraries:[prefix,...]}
     * ({@link LibraryScopePlugin}), none when the options do not set it.
     *
     * @param canonical the canonical options
     * @return the prefixes, as internal names
     * @throws IllegalArgumentException if the value is no bracketed list of non-empty package prefixes as internal
     *     names ending in {@code /} (no {@code .}, no {@code |}), or the options do not set {@code only-app:false}
     *     beside it
     */
    static List<String> analysedLibraries(final String canonical) {
        final List<String> pairs = List.of(canonical.split(";", -1));
        final String name = LibraryScopePlugin.OPTION + ":";
        for (final String pair : pairs) {
            if (!pair.startsWith(name)) {
                continue;
            }
            final String value = pair.substring(name.length());
            if (!value.startsWith("[") || !value.endsWith("]") || value.length() == 2) {
                throw new IllegalArgumentException("the option " + LibraryScopePlugin.OPTION
                        + " needs a list [prefix,...] of internal name prefixes: " + pair);
            }
            final List<String> prefixes = new ArrayList<>();
            for (final String prefix : value.substring(1, value.length() - 1).split(",", -1)) {
                prefixes.add(packagePrefix(prefix, pair));
            }
            if (!pairs.contains(ONLY_APP_FALSE)) {
                throw new IllegalArgumentException(
                        "the option " + LibraryScopePlugin.OPTION + " needs " + ONLY_APP_FALSE + " beside it");
            }
            return List.copyOf(prefixes);
        }
        return List.of();
    }

    /** The analysed library prefixes of the running analysis ({@link LibraryScopePlugin}), none in other scopes. */
    static List<String> analysedLibraries() {
        final String prefixes = property(ANALYSED_LIBRARIES);
        return prefixes.isEmpty() ? List.of() : List.of(prefixes.split("\\|", -1));
    }

    /** The prefixes of the option's value {@code [prefix,...]}; fails as {@link #contextClassesOption} describes. */
    private static List<String> contextClassesValue(final String value) {
        if (!value.startsWith("[") || !value.endsWith("]")) {
            throw new IllegalArgumentException(
                    "the option " + CONTEXT_CLASSES_OPTION + " needs a list [prefix,...], not " + value);
        }
        final List<String> prefixes = new ArrayList<>();
        for (final String prefix : value.substring(1, value.length() - 1).split(",", -1)) {
            if (prefix.isEmpty() || !prefix.equals(prefix.strip()) || prefix.contains(".") || prefix.contains("|")) {
                throw new IllegalArgumentException("the option " + CONTEXT_CLASSES_OPTION
                        + " needs non-empty internal name prefixes (with '/', no '.', '|' or white space, so one"
                        + " list has one key), not '" + prefix + "'");
            }
            prefixes.add(prefix);
        }
        return prefixes;
    }

    /**
     * One prefix of {@code analysed-libraries}, stripped: a package as an internal name ending in {@code /}.
     *
     * @param prefix the prefix as listed
     * @param pair the option pair that lists it, for the message
     * @return the stripped prefix
     * @throws IllegalArgumentException if the prefix is empty, does not end in {@code /}, or holds a {@code .} or a
     *     {@code |}
     */
    private static String packagePrefix(final String prefix, final String pair) {
        final String stripped = prefix.strip();
        if (stripped.isEmpty()) {
            throw new IllegalArgumentException(
                    "the option " + LibraryScopePlugin.OPTION + " names an empty prefix: " + pair);
        }
        if (!stripped.endsWith("/") || stripped.contains(".") || stripped.contains("|")) {
            throw new IllegalArgumentException("the option " + LibraryScopePlugin.OPTION
                    + " names a prefix that is no package as an internal name ending in /: " + pair);
        }
        return stripped;
    }

    /**
     * The options the analysis itself reads: the canonical options without the run's own options
     * {@value #CONTEXT_CLASSES_OPTION}, {@value #LIBRARY_CALLBACKS_OPTION}, {@value #INSTANCE_OF_FOLD_OPTION},
     * {@value #INSTANCELESS_TYPES_OPTION} and the
     * {@link #UNSAFE_RULE_OPTIONS}, which the analysis refuses as unknown keys. The {@code verify} value of
     * {@value #INSTANCE_OF_FOLD_OPTION} adds {@link InstanceOfFoldVerifier} to the plugins. Options that set
     * {@code analysed-libraries} lose that pair too and get {@link LibraryScopePlugin} first in the plugins
     * ({@link #withLibraryScopePlugin}).
     *
     * @param canonical the canonical options
     * @return the canonical options without those pairs
     */
    static String taieOptions(final String canonical) {
        final String analysed = withoutRunOptions(canonical);
        if (analysedLibraries(analysed).isEmpty()) {
            return analysed;
        }
        return withLibraryScopePlugin(analysed);
    }

    /**
     * Canonical options without the run's own options that {@link #taieOptions} names, with {@link InstanceOfFoldVerifier}
     * added to the plugins under the {@code verify} value of {@value #INSTANCE_OF_FOLD_OPTION}.
     */
    private static String withoutRunOptions(final String canonical) {
        final boolean verify = VERIFY.equals(instanceOfFold(canonical));
        final List<String> kept = new ArrayList<>();
        for (final String pair : canonical.split(";", -1)) {
            if (verify && pair.startsWith(PLUGINS + ":[")) {
                kept.add(pair.substring(0, pair.length() - 1) + "," + InstanceOfFoldVerifier.class.getName() + "]");
            } else if (!pair.startsWith(CONTEXT_CLASSES_OPTION + ":")
                    && !pair.startsWith(LIBRARY_CALLBACKS_OPTION + ":")
                    && !pair.startsWith(INSTANCE_OF_FOLD_OPTION + ":")
                    && !pair.startsWith(INSTANCELESS_TYPES_OPTION + ":")
                    && UNSAFE_RULE_OPTIONS.stream().noneMatch(rule -> pair.startsWith(rule + ":"))) {
                kept.add(pair);
            }
        }
        return String.join(";", kept);
    }

    /**
     * Options that set {@code analysed-libraries}, with that pair taken out and {@link LibraryScopePlugin} put first in
     * the plugins (a plugin list of its own when the options name none).
     */
    private static String withLibraryScopePlugin(final String analysed) {
        final String plugins = PLUGINS + ":[";
        final List<String> options = new ArrayList<>();
        boolean added = false;
        for (final String pair : analysed.split(";", -1)) {
            if (pair.startsWith(LibraryScopePlugin.OPTION + ":")) {
                continue;
            }
            if (pair.startsWith(plugins)) {
                options.add(plugins + LIBRARY_SCOPE_PLUGIN + "," + pair.substring(plugins.length()));
                added = true;
            } else {
                options.add(pair);
            }
        }
        if (!added) {
            options.add(plugins + LIBRARY_SCOPE_PLUGIN + "]");
        }
        return String.join(";", options);
    }

    /**
     * The {@link #UNSAFE_RULE_OPTIONS} that canonical options set, empty when they set none.
     *
     * @param canonical the canonical options
     * @return the names of the rule options set to {@code true}
     * @throws IllegalArgumentException if such an option has another value
     */
    static List<String> unsafeRulesOption(final String canonical) {
        final List<String> set = new ArrayList<>();
        for (final String pair : canonical.split(";", -1)) {
            for (final String rule : UNSAFE_RULE_OPTIONS) {
                if (pair.startsWith(rule + ":")) {
                    final String value = pair.substring(rule.length() + 1);
                    if (!value.equals("true")) {
                        throw new IllegalArgumentException("the option " + rule + " is true, not '" + value + "'");
                    }
                    set.add(rule);
                }
            }
        }
        return List.copyOf(set);
    }

    /**
     * Refuses a run with option {@value #UNSAFE_SUN_MISC_OFFSETS_OPTION} before the analysis starts if its jars have an
     * {@code Unsafe} offset site that is neither of the form premise field-offsets-have-a-field names nor read by hand
     * ({@link UnsafeOffsetUses}): the option rests on the premise. With option {@value #UNSAFE_OFFSET_UNIVERSE_OPTION}
     * too, every offset call must name its field by constants or have a row that names its fields: the universe reads
     * them from the bytecode only.
     *
     * @param canonical the canonical options
     * @param client the client jar, as the analysis reads it
     * @param libraries the library jars, as the analysis reads them
     * @throws IllegalStateException if the option is set and a site is not covered, naming each
     * @throws IOException if a jar or the list cannot be read
     */
    private static void refuseUnreadOffsets(final String canonical, final Path client, final List<Path> libraries)
            throws IOException {
        final List<String> rules = unsafeRulesOption(canonical);
        if (!rules.contains(UNSAFE_SUN_MISC_OFFSETS_OPTION)) {
            return;
        }
        final List<String> refusals =
                UnsafeOffsetUses.refusals(client, libraries, rules.contains(UNSAFE_OFFSET_UNIVERSE_OPTION));
        if (!refusals.isEmpty()) {
            throw new IllegalStateException(String.join(System.lineSeparator(), refusals));
        }
        for (final String line : UnsafeOffsetUses.told(client, libraries)) {
            LOG.log(System.Logger.Level.INFO, line);
        }
    }

    /**
     * The value of {@value #INSTANCE_OF_FOLD_OPTION} in canonical options, empty without the option.
     *
     * @param canonical the canonical options
     * @return {@code true}, {@code verify} or empty
     * @throws IllegalArgumentException if the option has another value
     */
    static String instanceOfFold(final String canonical) {
        final String name = INSTANCE_OF_FOLD_OPTION + ":";
        for (final String pair : canonical.split(";", -1)) {
            if (pair.startsWith(name)) {
                final String value = pair.substring(name.length());
                if (!List.of("true", VERIFY).contains(value)) {
                    throw new IllegalArgumentException(
                            "the option " + INSTANCE_OF_FOLD_OPTION + " is true or verify, not '" + value + "'");
                }
                return value;
            }
        }
        return "";
    }

    /**
     * The classes that canonical options name in {@value #INSTANCELESS_TYPES_OPTION}, empty without the option.
     *
     * @param canonical the canonical options
     * @return the internal names, in the option's order
     * @throws IllegalArgumentException if the value is no list {@code [type,...]} of distinct internal names
     */
    static List<String> instancelessTypes(final String canonical) {
        final String name = INSTANCELESS_TYPES_OPTION + ":";
        for (final String pair : canonical.split(";", -1)) {
            if (pair.startsWith(name)) {
                final String value = pair.substring(name.length());
                final String list =
                        value.startsWith("[") && value.endsWith("]") ? value.substring(1, value.length() - 1) : "";
                final List<String> types = List.of(list.split(",", -1));
                if (types.stream().distinct().count() != types.size()
                        || types.stream().anyMatch(type -> !type.matches("[^\\s.|;:\\[\\]]+"))) {
                    throw new IllegalArgumentException("the option " + INSTANCELESS_TYPES_OPTION
                            + " is a list [type,...] of distinct internal names, not '" + value + "'");
                }
                return types;
            }
        }
        return List.of();
    }

    /** The client jar before the fold, empty unless the running analysis folds {@code instanceof} tests. */
    static Optional<Path> unfoldedClient() {
        final String client = property(UNFOLDED_CLIENT);
        return client.isEmpty() ? Optional.empty() : Optional.of(Path.of(client));
    }

    /** The classes whose {@code instanceof} tests the running analysis folds, as internal names. */
    static Set<String> instancelessClasses() {
        final String classes = property(INSTANCELESS);
        return classes.isEmpty() ? Set.of() : Set.of(classes.split("\\|", -1));
    }

    private static String required(final Properties profile, final String name) {
        final String value = profile.getProperty(name, "").strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("the call graph profile sets no " + name);
        }
        return value;
    }

    /** The version's call graph directory of the running analysis. */
    static Path output() {
        return Path.of(property(OUTPUT));
    }

    /** The client jar of the running analysis. */
    static Path client() {
        return Path.of(property(CLIENT));
    }

    /** The further entry methods of the running analysis. */
    static List<String> entries() {
        final String entries = property(ENTRIES);
        return entries.isEmpty() ? List.of() : List.of(entries.split("\\|", -1));
    }

    /** The fingerprint roots of the running analysis. */
    static List<String> roots() {
        final String roots = property(ROOTS);
        return roots.isEmpty() ? List.of() : List.of(roots.split("\\|", -1));
    }

    /** The fingerprint scopes of the running analysis. */
    static List<String> scopes() {
        final String scopes = property(SCOPES);
        return scopes.isEmpty() ? List.of() : List.of(scopes.split("\\|", -1));
    }

    /** The further context classes of the running analysis, as internal name prefixes; empty when it names none. */
    static List<String> contextClasses() {
        final String prefixes = property(CONTEXT_CLASSES);
        return prefixes.isEmpty() ? List.of() : List.of(prefixes.split("\\|", -1));
    }

    /** Whether the running analysis gives the library callback callers call-site contexts. */
    static boolean libraryCallbacks() {
        return !property(LIBRARY_CALLBACKS).isEmpty();
    }

    /** Whether the running analysis gives the library callback callers their contexts at client call sites only. */
    static boolean libraryCallbacksAtClientSitesOnly() {
        return LIBRARY_CALLBACKS_CLIENT_SITES.equals(property(LIBRARY_CALLBACKS));
    }

    /** The {@link #UNSAFE_RULE_OPTIONS} the running analysis sets. */
    static List<String> unsafeRules() {
        final String rules = property(UNSAFE_RULES);
        return rules.isEmpty() ? List.of() : List.of(rules.split("\\|", -1));
    }

    /** The probe profile's server getter of the running analysis, as a method key. */
    static String serverGetter() {
        final String getter = property(SERVER_GETTER);
        if (getter.isEmpty()) {
            throw new IllegalStateException("the run names no server getter");
        }
        return getter;
    }

    /** The time limit of the running analysis in seconds, {@link #NO_TIME_LIMIT} unless it is a probe. */
    static int timeLimit() {
        return Integer.parseInt(property(TIME_LIMIT));
    }

    /** The key lines of the running analysis. */
    static List<String> key() {
        return List.of(property(KEY).split("\n", -1));
    }

    /** The directory {@value #LIBRARY_DATA} names, null when the build does not set it (a test's run). */
    private static @Nullable Path libraryData() {
        final String directory = System.getProperty(LIBRARY_DATA);
        return directory == null ? null : Path.of(directory);
    }

    private static String property(final String name) {
        final String value = System.getProperty(name);
        if (value == null) {
            throw new IllegalStateException("the call graph plugins run only under CallGraphRun (" + name + " unset)");
        }
        return value;
    }
}
