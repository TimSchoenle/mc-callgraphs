package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.Literal;
import pascal.taie.ir.exp.MethodHandle;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.FieldStmt;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;

/**
 * Option {@code serial-fields-closure}: whether the code a class's static initialiser runs before it stores its
 * {@code serialPersistentFields} (and the initialisers of its supertypes) can look the class's serialization descriptor
 * up while the field is still null. It can when its call closure by class hierarchy analysis, over every class the
 * analysis knows, reaches {@code ObjectStreamClass#lookup}, {@code lookupAny}, the {@code ObjectStreamClass} constructor,
 * its {@code getDeclaredSerialFields}, or a load of the field itself.
 *
 * <p>The closure follows every call (a virtual or interface call to the method each known subclass of the reference's
 * class selects), every class initialisation (an instantiation or a static field access or call of another class runs
 * that class's initialiser and those of its supertypes), the implementation method of a {@code LambdaMetafactory}
 * call site, and {@code toString} of each reference argument of a {@code StringConcatFactory} site. It answers "not
 * harmless" for anything it cannot follow: any other {@code invokedynamic}, a signature-polymorphic call
 * ({@code MethodHandle}, {@code VarHandle}), a reflective call ({@link #REFLECTIVE}), a call or class it cannot resolve,
 * a native method other than {@code registerNatives}, {@code initIDs} and the {@link #INTRINSICS}, and a closure of
 * more than {@link #CAP} methods. The native rule rests on two premises: {@code register-natives-no-serial-lookup}, the
 * JDK's native {@code registerNatives} / {@code initIDs} methods called from class initialisers do not call back into
 * Java code that looks up a serialization descriptor; and {@code intrinsics-no-serial-lookup}, the natives of {@link #INTRINSICS} do not call
 * back into Java code that looks up a serialization descriptor.
 */
final class InitialiserClosure {

    /** The most methods a closure may hold; a larger one answers "not harmless" (a bound of our own, not a JDK fact). */
    static final int CAP = 5_000;

    private static final String DESCRIPTOR_CLASS = "java.io.ObjectStreamClass";
    private static final Set<String> DESCRIPTOR_ENTRIES =
            Set.of("lookup", "lookupAny", "<init>", "getDeclaredSerialFields");
    private static final Set<String> PERMITTED_NATIVES = Set.of("registerNatives", "initIDs");

    /**
     * Premise intrinsics-no-serial-lookup: the JDK natives, as {@code class#name}, that do not call back into Java code that looks up a
     * serialization descriptor. The {@code jdk.internal.misc.Unsafe} names are the natives of the analysed JDK 25.0.5
     * that the premise's list names ({@code compareAndSet*}, {@code compareAndExchange*}, {@code get*}, {@code put*},
     * the offset, base, scale, memory and fence natives); its {@code storeFence} and {@code loadFence} are not native.
     */
    private static final Set<String> INTRINSICS = Set.of(
            "jdk.internal.misc.Unsafe#allocateMemory0",
            "jdk.internal.misc.Unsafe#arrayBaseOffset0",
            "jdk.internal.misc.Unsafe#arrayIndexScale0",
            "jdk.internal.misc.Unsafe#compareAndExchangeInt",
            "jdk.internal.misc.Unsafe#compareAndExchangeLong",
            "jdk.internal.misc.Unsafe#compareAndExchangeReference",
            "jdk.internal.misc.Unsafe#compareAndSetInt",
            "jdk.internal.misc.Unsafe#compareAndSetLong",
            "jdk.internal.misc.Unsafe#compareAndSetReference",
            "jdk.internal.misc.Unsafe#copyMemory0",
            "jdk.internal.misc.Unsafe#fullFence",
            "jdk.internal.misc.Unsafe#getBoolean",
            "jdk.internal.misc.Unsafe#getBooleanVolatile",
            "jdk.internal.misc.Unsafe#getByte",
            "jdk.internal.misc.Unsafe#getByteVolatile",
            "jdk.internal.misc.Unsafe#getChar",
            "jdk.internal.misc.Unsafe#getCharVolatile",
            "jdk.internal.misc.Unsafe#getDouble",
            "jdk.internal.misc.Unsafe#getDoubleVolatile",
            "jdk.internal.misc.Unsafe#getFloat",
            "jdk.internal.misc.Unsafe#getFloatVolatile",
            "jdk.internal.misc.Unsafe#getInt",
            "jdk.internal.misc.Unsafe#getIntVolatile",
            "jdk.internal.misc.Unsafe#getLoadAverage0",
            "jdk.internal.misc.Unsafe#getLong",
            "jdk.internal.misc.Unsafe#getLongVolatile",
            "jdk.internal.misc.Unsafe#getReference",
            "jdk.internal.misc.Unsafe#getReferenceVolatile",
            "jdk.internal.misc.Unsafe#getShort",
            "jdk.internal.misc.Unsafe#getShortVolatile",
            "jdk.internal.misc.Unsafe#getUncompressedObject",
            "jdk.internal.misc.Unsafe#objectFieldOffset0",
            "jdk.internal.misc.Unsafe#objectFieldOffset1",
            "jdk.internal.misc.Unsafe#putBoolean",
            "jdk.internal.misc.Unsafe#putBooleanVolatile",
            "jdk.internal.misc.Unsafe#putByte",
            "jdk.internal.misc.Unsafe#putByteVolatile",
            "jdk.internal.misc.Unsafe#putChar",
            "jdk.internal.misc.Unsafe#putCharVolatile",
            "jdk.internal.misc.Unsafe#putDouble",
            "jdk.internal.misc.Unsafe#putDoubleVolatile",
            "jdk.internal.misc.Unsafe#putFloat",
            "jdk.internal.misc.Unsafe#putFloatVolatile",
            "jdk.internal.misc.Unsafe#putInt",
            "jdk.internal.misc.Unsafe#putIntVolatile",
            "jdk.internal.misc.Unsafe#putLong",
            "jdk.internal.misc.Unsafe#putLongVolatile",
            "jdk.internal.misc.Unsafe#putReference",
            "jdk.internal.misc.Unsafe#putReferenceVolatile",
            "jdk.internal.misc.Unsafe#putShort",
            "jdk.internal.misc.Unsafe#putShortVolatile",
            "jdk.internal.misc.Unsafe#setMemory0",
            "jdk.internal.misc.Unsafe#staticFieldBase0",
            "jdk.internal.misc.Unsafe#staticFieldOffset0",
            "java.lang.System#arraycopy",
            "java.lang.Float#floatToRawIntBits",
            "java.lang.Float#intBitsToFloat",
            "java.lang.Double#doubleToRawLongBits",
            "java.lang.Double#longBitsToDouble",
            "java.lang.Class#getPrimitiveClass",
            "java.lang.Object#hashCode",
            "java.lang.Object#getClass",
            "java.lang.Throwable#fillInStackTrace",
            "java.lang.Thread#currentThread");

    private static final String LAMBDA_FACTORY = "java.lang.invoke.LambdaMetafactory";
    private static final String CONCAT_FACTORY = "java.lang.invoke.StringConcatFactory";
    private static final String OBJECT = "java.lang.Object";
    private static final String TO_STRING = "toString";

    /** The reflective entry points, as {@code class#name}: each may run code the closure cannot see. */
    private static final Set<String> REFLECTIVE = Set.of(
            "java.lang.reflect.Method#invoke",
            "java.lang.reflect.Constructor#newInstance",
            "java.lang.Class#newInstance",
            "java.lang.Class#forName",
            "java.lang.invoke.MethodHandles$Lookup#ensureInitialized",
            "java.lang.reflect.Field#get",
            "java.lang.reflect.Field#set");

    private final ClassHierarchy hierarchy;
    private final JClass owner;
    private final JField field;
    private final Set<JMethod> reached = new HashSet<>();
    private final Set<JClass> initialised = new HashSet<>();
    private final Deque<JMethod> pending = new ArrayDeque<>();
    private @Nullable String refusal;

    private InitialiserClosure(final ClassHierarchy hierarchy, final JField field) {
        this.hierarchy = hierarchy;
        this.owner = field.getDeclaringClass();
        this.field = field;
    }

    /**
     * Why the given statements (of the owner's initialiser before the store, and of its supertypes' initialisers) may
     * look up the owner's descriptor before the store, or null when they cannot.
     */
    static @Nullable String refusal(
            final ClassHierarchy hierarchy, final JField field, final Collection<Stmt> statements) {
        final InitialiserClosure closure = new InitialiserClosure(hierarchy, field);
        closure.initialised.add(closure.owner);
        for (final Stmt stmt : statements) {
            closure.visit(stmt);
            if (closure.refusal != null) {
                return closure.refusal;
            }
        }
        while (!closure.pending.isEmpty() && closure.refusal == null) {
            closure.scan(closure.pending.pop());
        }
        return closure.refusal;
    }

    /** Scans the body of a reached method. */
    private void scan(final JMethod method) {
        if (method.isAbstract()) {
            return;
        }
        if (method.isNative()) {
            if (!PERMITTED_NATIVES.contains(method.getName())
                    && !INTRINSICS.contains(method.getDeclaringClass().getName() + '#' + method.getName())) {
                this.refuse("native " + method.getSignature());
            }
            return;
        }
        for (final Stmt stmt : method.getIR().getStmts()) {
            this.visit(stmt);
            if (this.refusal != null) {
                return;
            }
        }
    }

    /** Adds the code one statement runs; every statement but a call, an instantiation and a static access runs none. */
    private void visit(final Stmt stmt) {
        switch (stmt) {
            case Invoke invoke -> this.call(invoke);
            case New created -> {
                if (created.getRValue() instanceof NewInstance instance) {
                    this.initialise(instance.getType().getJClass());
                }
            }
            case FieldStmt<?, ?> access -> this.access(access);
            default -> {
                // No code runs and no class is initialised.
            }
        }
    }

    /** A static field access initialises the class declaring the resolved field; a load of the field is a reader. */
    private void access(final FieldStmt<?, ?> access) {
        final JField resolved = access.getFieldRef().resolveNullable();
        if (access instanceof LoadField && this.field.equals(resolved)) {
            this.refuse("loads " + this.field.getSignature());
            return;
        }
        if (!access.isStatic()) {
            return;
        }
        if (resolved == null) {
            this.refuse("unresolved field " + access.getFieldRef());
            return;
        }
        this.initialise(resolved.getDeclaringClass());
    }

    /** Adds the methods a call may run. */
    private void call(final Invoke invoke) {
        if (invoke.isDynamic()) {
            this.dynamic(invoke);
            return;
        }
        final MethodRef ref = invoke.getMethodRef();
        final JClass declaring = ref.getDeclaringClass();
        if (ref.isPolymorphicSignature()) {
            this.refuse("method handle call " + ref);
            return;
        }
        if (REFLECTIVE.contains(declaring.getName() + '#' + ref.getName())) {
            this.refuse("reflective call " + ref);
            return;
        }
        if (declaring.isPhantom()) {
            this.refuse("phantom call " + ref);
            return;
        }
        if (invoke.isStatic() || invoke.isSpecial()) {
            final JMethod target = ref.resolveNullable();
            if (target == null) {
                this.refuse("unresolved call " + ref);
                return;
            }
            if (invoke.isStatic()) {
                this.initialise(target.getDeclaringClass());
            }
            this.add(target);
            return;
        }
        this.dispatch(declaring, ref);
    }

    /** Adds the method each known concrete subclass of a class selects for a virtual or interface call. */
    private void dispatch(final JClass declaring, final MethodRef ref) {
        for (final JClass subclass : this.hierarchy.getAllSubclassesOf(declaring)) {
            if (subclass.isInterface() || subclass.isAbstract()) {
                continue;
            }
            final JMethod target = this.hierarchy.dispatch(subclass, ref);
            if (target != null) {
                this.add(target);
            }
            if (this.refusal != null) {
                return;
            }
        }
    }

    /**
     * Follows a {@code LambdaMetafactory} site to its implementation method and a {@code StringConcatFactory} site to
     * {@code toString} of its reference arguments; any other bootstrap may run any code.
     */
    private void dynamic(final Invoke invoke) {
        final InvokeDynamic site = (InvokeDynamic) invoke.getInvokeExp();
        final String bootstrap =
                site.getBootstrapMethodRef().getDeclaringClass().getName();
        if (bootstrap.equals(LAMBDA_FACTORY)) {
            for (final Literal argument : site.getBootstrapArgs()) {
                if (argument instanceof MethodHandle handle && handle.isMethodRef()) {
                    final JMethod target = handle.getMethodRef().resolveNullable();
                    if (target == null) {
                        this.refuse("unresolved lambda implementation " + handle.getMethodRef());
                        return;
                    }
                    this.initialise(target.getDeclaringClass());
                    this.add(target);
                }
            }
            return;
        }
        if (bootstrap.equals(CONCAT_FACTORY)) {
            this.concatenation(site.getArgs());
            return;
        }
        this.refuse("invokedynamic " + site.getBootstrapMethodRef());
    }

    /** Adds {@code toString} of each reference argument of a string concatenation, by its static type. */
    private void concatenation(final List<Var> arguments) {
        final JClass object = this.hierarchy.getJREClass(OBJECT);
        final JMethod toString = object == null ? null : object.getDeclaredMethod(TO_STRING);
        if (toString == null) {
            this.refuse("no " + OBJECT + "#" + TO_STRING);
            return;
        }
        for (final Var argument : arguments) {
            if (argument.getType() instanceof ClassType type) {
                this.dispatch(type.getJClass(), toString.getRef());
            } else if (argument.getType() instanceof ArrayType) {
                // An array inherits Object#toString.
                this.add(toString);
            }
            if (this.refusal != null) {
                return;
            }
        }
    }

    /** Adds the initialisers a class's initialisation runs: its own and those of its supertypes not yet initialised. */
    private void initialise(final @Nullable JClass type) {
        if (type == null) {
            this.refuse("unresolved class");
            return;
        }
        if (!this.initialised.add(type)) {
            return;
        }
        if (type.isPhantom()) {
            this.refuse("phantom class " + type.getName());
            return;
        }
        final JMethod init = type.getClinit();
        if (init != null) {
            this.add(init);
        }
        final JClass parent = type.getSuperClass();
        if (parent != null) {
            this.initialise(parent);
        }
        for (final JClass implemented : type.getInterfaces()) {
            this.initialise(implemented);
        }
    }

    /** Adds a reached method: refuses a descriptor entry and a closure past the cap. */
    private void add(final JMethod method) {
        if (this.refusal != null || !this.reached.add(method)) {
            return;
        }
        if (method.getDeclaringClass().getName().equals(DESCRIPTOR_CLASS)
                && DESCRIPTOR_ENTRIES.contains(method.getName())) {
            this.refuse("reaches " + method.getSignature());
            return;
        }
        if (this.reached.size() > CAP) {
            this.refuse("closure over " + CAP + " methods");
            return;
        }
        this.pending.push(method);
    }

    private void refuse(final String reason) {
        if (this.refusal == null) {
            this.refusal = reason;
        }
    }
}
