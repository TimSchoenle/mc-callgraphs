package de.timscho.mccallgraphs.solve;

import java.io.Serializable;
import java.lang.invoke.LambdaMetafactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.IntLiteral;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.Literal;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

/**
 * The casts a lambda object passes at run time but not in the analysis: the class
 * {@code LambdaMetafactory#altMetafactory} generates implements the functional interface and the interfaces its flags
 * add ({@code Serializable} for {@code FLAG_SERIALIZABLE}, each marker interface for {@code FLAG_MARKERS}). The Tai-e
 * fork types the lambda object by a synthetic class that implements all of them (its {@code LambdaClasses}), so the
 * analysis passes most lambda objects by itself and this model is the fallback for the rest: a marker interface that is
 * a phantom class (kept on the synthetic class, but no interface to the subtype check) or has no class, a creation
 * whose functional interface is missing or whose added class is no interface, and a malformed bridge list. Such an
 * object is dropped by a cast to an added interface that its type does not reach. (A marker equal to the functional
 * interface leaves the object typed by that interface, which reaches it: a candidate here that passes nothing.) javac
 * casts the {@code invokedynamic} result of an intersection-typed lambda ({@code (Runnable & Serializable) () -> ...})
 * to each added interface, and any later cast of the object (after a deserialization round trip, in a method taking
 * {@code Object}, of an erased generic) can be one too.
 *
 * <p>The analysis filters the same way where an object is stored into an array, by the element type of the array
 * object (the run time's {@code ArrayStoreException} check): such a lambda stored into an array of the added interface
 * is dropped there too. And it filters a load from a merged array object (the fork's {@code reflective-array-merge}) by
 * the type of the loaded variable, which drops such a lambda a third time.
 *
 * <p>The candidates are the casts to an interface type, as every added interface is one (a cast to {@code Object}
 * passes by the object's own type), and the array stores whose array may be an array of an interface (its variable
 * is typed by an array of {@code Object} or of an interface, or by no array type) and whose value may be a lambda
 * object (its variable is typed by {@code Object} or an interface), and, with merged arrays, the array loads whose
 * loaded variable is typed by an interface or by a phantom class, which may be one. Whether a lambda object passes a
 * candidate is decided per object, from the flags of the {@code invokedynamic} that created it.
 *
 * <p>Not covered yet: the plugins that filter a flow by a declared type drop such a lambda too, namely
 * {@code LambdaAnalysis} (a captured or passed value into a lambda body's parameter, the body's result),
 * {@code ReflectiveActionModel} (reflective arguments and field sets), {@link VarHandlePlugin} and
 * {@link DeserializationPlugin}; a cast to a phantom marker, which is no candidate; and a call through a method of an added interface the object's type does not reach (a
 * marker's default method) has no target.
 */
final class LambdaInterfaceCasts {

    private static final String ALT_METAFACTORY = "altMetafactory";

    /**
     * The index of the flags among the static arguments of {@code altMetafactory}: after the interface method type,
     * the implementation method handle and the instantiated method type (its documented argument order).
     */
    private static final int FLAGS = 3;

    /** {@link #beyondTypeByIndex}: the object was not asked about yet. */
    private static final byte UNKNOWN = 0;

    /** {@link #beyondTypeByIndex}: the object passes nothing beyond its type. */
    private static final byte PASSES_NONE = 1;

    /** {@link #beyondTypeByIndex}: the object may pass a type beyond its own. */
    private static final byte MAY_PASS = 2;

    private final TypeSystem types;

    /** The added interfaces, by each {@code invokedynamic} call noted or asked about (none for most). */
    private final Map<Invoke, List<Type>> added = new HashMap<>();

    /** Every interface some creation adds, among the creations computed so far ({@link #added}). */
    private final Set<Type> seen = new HashSet<>();

    /** The interfaces of {@link #seen} not yet handed out by {@link #takeNewInterfaces()}. */
    private final List<Type> fresh = new ArrayList<>();

    /**
     * Whether each object may pass beyond its type ({@link #mayPassBeyondType}), by the object's index (the heap
     * model's dense index): {@link #UNKNOWN} until asked, then {@link #PASSES_NONE} or {@link #MAY_PASS}. It answers
     * the repeated question of the store watches without the probe of {@link #added} by creation and the comparison
     * with the object's type.
     */
    private byte[] beyondTypeByIndex = new byte[0];

    /** The probes of {@link #added}, for {@link #creationProbes}. */
    private int creationProbes;

    /** The decisions {@link Passes#test} computed, for {@link #passDecisions}. */
    private int passDecisions;

    LambdaInterfaceCasts(final TypeSystem types) {
        this.types = types;
    }

    /**
     * The candidates of the method, in statement order: its casts to an interface type ({@link Cast}), its array stores a
     * lambda object may be dropped at ({@link StoreArray}) and, with merged arrays, its array loads one may be dropped at
     * ({@link LoadArray}).
     */
    static List<Stmt> candidates(final JMethod method, final boolean mergedArrays) {
        if (method.isAbstract() || method.isNative()) {
            return List.of();
        }
        final List<Stmt> candidates = new ArrayList<>();
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (isCandidate(stmt, mergedArrays)) {
                candidates.add(stmt);
            }
        }
        return List.copyOf(candidates);
    }

    private static boolean isCandidate(final Stmt stmt, final boolean mergedArrays) {
        return switch (stmt) {
            case Cast cast -> isInterface(cast.getRValue().getCastType());
            case StoreArray store -> mayDropLambda(store);
            case LoadArray load -> mergedArrays && mayDropLambda(load);
            default -> false;
        };
    }

    /**
     * Whether the store may drop a lambda object: its value may be one, and its array may be an array object whose
     * element type is an interface (an array of a class or of arrays holds no lambda object at run time).
     */
    private static boolean mayDropLambda(final StoreArray store) {
        final Type value = store.getRValue().getType();
        final Type array = store.getArrayAccess().getBase().getType();
        return (isObject(value) || isInterface(value))
                && (!(array instanceof ArrayType arrayType)
                        || isObject(arrayType.elementType())
                        || isInterface(arrayType.elementType()));
    }

    /** Whether a load from a merged array may drop a lambda object: the loaded variable's type may be an interface. */
    private static boolean mayDropLambda(final LoadArray load) {
        final Type loaded = load.getLValue().getType();
        return isInterface(loaded)
                || (loaded instanceof ClassType classType
                        && classType.getJClass() != null
                        && classType.getJClass().isPhantom());
    }

    private static boolean isInterface(final Type type) {
        return type instanceof ClassType classType
                && classType.getJClass() != null
                && classType.getJClass().isInterface();
    }

    private static boolean isObject(final Type type) {
        return type instanceof ClassType classType && classType.getName().equals(Object.class.getName());
    }

    /**
     * Whether the lambda object passes a cast to the type (or a store into an array of it) that the analysis filters
     * it out at: its class implements
     * the type through an interface its {@code altMetafactory} flags add, and not through the functional interface.
     */
    boolean passes(final Obj lambda, final Type castType) {
        return this.passesAdded(lambda, this.addedOf(lambda), castType);
    }

    /** {@link #passes} with the interfaces the lambda object's creation adds ({@link #addedOf}) given. */
    private boolean passesAdded(final Obj lambda, final List<Type> interfaces, final Type castType) {
        return !interfaces.isEmpty()
                && !this.types.isSubtype(castType, lambda.getType())
                && interfaces.stream().anyMatch(type -> this.types.isSubtype(castType, type));
    }

    /**
     * Whether the lambda object may pass a cast or store that the analysis filters it out at: if not, {@link #passes}
     * holds for no type, as the object's creation adds no interface or the object's type declares each one it adds.
     * Asked before the sets the object meets are scanned, and decided once per object of a heap model
     * ({@link #beyondTypeByIndex}): most lambdas add no interface, and the lambda model types nearly all others by a
     * class that declares the added ones (the class comment has the exceptions).
     */
    boolean mayPassBeyondType(final Obj lambda) {
        final int index = lambda.getIndex();
        if (index < 0) {
            return this.decideBeyondType(lambda);
        }
        if (index >= this.beyondTypeByIndex.length) {
            this.beyondTypeByIndex =
                    Arrays.copyOf(this.beyondTypeByIndex, Math.max(index + 1, 2 * this.beyondTypeByIndex.length));
        }
        final byte known = this.beyondTypeByIndex[index];
        if (known != UNKNOWN) {
            return known == MAY_PASS;
        }
        final boolean mayPass = this.decideBeyondType(lambda);
        this.beyondTypeByIndex[index] = mayPass ? MAY_PASS : PASSES_NONE;
        return mayPass;
    }

    private boolean decideBeyondType(final Obj lambda) {
        final List<Type> interfaces = this.addedOf(lambda);
        return !interfaces.isEmpty() && !implementsDirectly(lambda.getType(), interfaces);
    }

    /**
     * Whether the type is a class of the lambda model that declares each of the interfaces as its direct
     * superinterface. Every supertype of such an interface is then a supertype of the type. Read from the declared
     * superinterfaces, as a subtype query could build the index of the class hierarchy earlier than the analysis does.
     */
    private static boolean implementsDirectly(final Type type, final List<Type> interfaces) {
        if (!(type instanceof ClassType classType)
                || classType.getJClass() == null
                || !LambdaAnalysis.isLambdaClass(classType.getJClass())) {
            return false;
        }
        final Collection<JClass> declared = classType.getJClass().getInterfaces();
        for (final Type added : interfaces) {
            if (!isInterface(added) || !declared.contains(((ClassType) added).getJClass())) {
                return false;
            }
        }
        return true;
    }

    /**
     * The decision of {@link #passes} for one lambda object over many types, each type decided once: a store watch
     * tests one lambda object against every array object of a set, and most of them share a few element types. The
     * caller asks {@link #mayPassBeyondType} first, so this computes no creation (and sees no interface) of its own.
     */
    Passes passesOf(final Obj lambda) {
        return new Passes(lambda, this.addedOf(lambda));
    }

    /** The probes of the added interfaces by creation so far, for the tests of the memos in front of them. */
    int creationProbes() {
        return this.creationProbes;
    }

    /** The decisions of {@link Passes#test} computed (not taken from its memo) so far, for the tests of that memo. */
    int passDecisions() {
        return this.passDecisions;
    }

    /** {@link #passes} for one lambda object, memoised by type ({@link #passesOf}). */
    final class Passes {

        private final Obj lambda;

        private final List<Type> interfaces;

        private final Map<Type, Boolean> byType = new HashMap<>();

        private Passes(final Obj lambda, final List<Type> interfaces) {
            this.lambda = lambda;
            this.interfaces = interfaces;
        }

        /** Whether the lambda object passes a cast to the type, as {@link LambdaInterfaceCasts#passes} decides. */
        boolean test(final Type castType) {
            if (this.interfaces.isEmpty()) {
                return false;
            }
            final Boolean known = this.byType.get(castType);
            if (known != null) {
                return known;
            }
            final boolean decided = LambdaInterfaceCasts.this.passesAdded(this.lambda, this.interfaces, castType);
            LambdaInterfaceCasts.this.passDecisions++;
            this.byType.put(castType, decided);
            return decided;
        }
    }

    /**
     * Computes the added interfaces of each {@code invokedynamic} call of the method, so that every interface a lambda
     * object created there can add is seen ({@link #mayPass}) before the object exists: the analysis reaches a method
     * before it runs its statements. This relies on every lambda object's creating {@code invokedynamic} being in the
     * IR of a reached method when the method is noted; a plugin that adds an {@code invokedynamic} to a method later
     * would have to note it too, or a cast that only its lambdas pass would never be watched.
     */
    void noteCreations(final JMethod method) {
        if (method.isAbstract() || method.isNative()) {
            return;
        }
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof Invoke invoke && invoke.isDynamic()) {
                this.addedOfCreation(invoke);
            }
        }
    }

    /**
     * Whether some lambda object can pass a cast to the type that the analysis filters it out at, by the interfaces
     * seen so far: false when no seen interface implements the type, as {@link #passes} then holds for no object.
     */
    boolean mayPass(final Type castType) {
        for (final Type type : this.seen) {
            if (this.types.isSubtype(castType, type)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The interfaces seen ({@link #mayPass}) since the last call, in the order first seen; empty when none. A watch of
     * casts calls it after each computation that may see one, to watch the casts that may pass from then on.
     */
    List<Type> takeNewInterfaces() {
        if (this.fresh.isEmpty()) {
            return List.of();
        }
        final List<Type> taken = List.copyOf(this.fresh);
        this.fresh.clear();
        return taken;
    }

    /** The interfaces the lambda object's creation adds, none for an object that no invokedynamic call creates. */
    private List<Type> addedOf(final Obj lambda) {
        if (!(lambda instanceof MockObj mock) || !(mock.getAllocation() instanceof Invoke creation)) {
            return List.of();
        }
        return this.addedOfCreation(creation);
    }

    /** The interfaces the creation adds, computed once; a first-seen interface is kept for {@link #mayPass}. */
    private List<Type> addedOfCreation(final Invoke creation) {
        this.creationProbes++;
        final List<Type> known = this.added.get(creation);
        if (known != null) {
            return known;
        }
        final List<Type> interfaces = this.addedInterfaces(creation);
        this.added.put(creation, interfaces);
        for (final Type type : interfaces) {
            if (this.seen.add(type)) {
                this.fresh.add(type);
            }
        }
        return interfaces;
    }

    /**
     * The interfaces the flags of a lambda's {@code altMetafactory} call add; none for another bootstrap. Static
     * arguments not of the documented kinds fail the call site's linkage at run time, so such a call adds none.
     */
    private List<Type> addedInterfaces(final Invoke creation) {
        if (!isAltMetafactory(creation)) {
            return List.of();
        }
        final List<Literal> arguments = ((InvokeDynamic) creation.getInvokeExp()).getBootstrapArgs();
        if (arguments.size() <= FLAGS || !(arguments.get(FLAGS) instanceof IntLiteral flagsLiteral)) {
            return List.of();
        }
        final int flags = flagsLiteral.getValue();
        final List<Type> interfaces = new ArrayList<>();
        if ((flags & LambdaMetafactory.FLAG_SERIALIZABLE) != 0) {
            interfaces.add(this.types.getClassType(Serializable.class.getName()));
        }
        if ((flags & LambdaMetafactory.FLAG_MARKERS) != 0) {
            final Optional<List<Type>> markers = markers(arguments);
            if (markers.isEmpty()) {
                return List.of();
            }
            interfaces.addAll(markers.get());
        }
        return List.copyOf(interfaces);
    }

    private static boolean isAltMetafactory(final Invoke invoke) {
        if (!invoke.isDynamic()) {
            return false;
        }
        final MethodRef bootstrap = ((InvokeDynamic) invoke.getInvokeExp()).getBootstrapMethodRef();
        return bootstrap.getName().equals(ALT_METAFACTORY)
                && bootstrap.getDeclaringClass().getName().equals(LambdaMetafactory.class.getName());
    }

    /** The marker interfaces after the flags (their count, then a class literal each); empty when malformed. */
    private static Optional<List<Type>> markers(final List<Literal> arguments) {
        final int countIndex = FLAGS + 1;
        if (arguments.size() <= countIndex || !(arguments.get(countIndex) instanceof IntLiteral countLiteral)) {
            return Optional.empty();
        }
        final int end = countIndex + 1 + countLiteral.getValue();
        if (countLiteral.getValue() < 0 || end > arguments.size()) {
            return Optional.empty();
        }
        final List<Type> markers = new ArrayList<>();
        for (int index = countIndex + 1; index < end; index++) {
            if (!(arguments.get(index) instanceof ClassLiteral marker)) {
                return Optional.empty();
            }
            markers.add(marker.getTypeValue());
        }
        return Optional.of(markers);
    }
}
