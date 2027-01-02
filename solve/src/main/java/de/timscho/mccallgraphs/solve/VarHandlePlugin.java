package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.Serializable;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import pascal.taie.World;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.ArrayIndex;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.PointerDescriptor;
import pascal.taie.analysis.pta.core.cs.element.StaticField;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.reflection.JdkMemberFilter;
import pascal.taie.analysis.pta.plugin.reflection.LazyMembers;
import pascal.taie.analysis.pta.plugin.reflection.MemberObjs;
import pascal.taie.analysis.pta.plugin.util.CSObjs;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ArithmeticExp;
import pascal.taie.ir.exp.ArrayAccess;
import pascal.taie.ir.exp.BinaryExp;
import pascal.taie.ir.exp.BitwiseExp;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.ConditionExp;
import pascal.taie.ir.exp.FieldAccess;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.IntLiteral;
import pascal.taie.ir.exp.InvokeExp;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.InvokeStatic;
import pascal.taie.ir.exp.NewArray;
import pascal.taie.ir.exp.RValue;
import pascal.taie.ir.exp.ShiftExp;
import pascal.taie.ir.exp.StaticFieldAccess;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Binary;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.DefinitionStmt;
import pascal.taie.ir.stmt.If;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Return;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.language.classes.AmbiguousMemberException;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.ClassMember;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Modifier;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.PrimitiveType;
import pascal.taie.language.type.ReferenceType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

/**
 * Analysis plugin for the reference accesses of {@code VarHandle}s and of {@code jdk.internal.misc.Unsafe}, whose access
 * methods are native (signature polymorphic for a handle), so that the analysis moves no object through them: an object
 * a {@code ConcurrentLinkedQueue} or an {@code AtomicReference} holds would never reach the code that takes it out.
 *
 * <p>A handle is resolved when every definition of the call's receiver is, through copies and casts, a static final
 * field whose every store in its class is a resolved handle, or a handle factory with constant arguments:
 * {@code MethodHandles.Lookup#findVarHandle} and {@code #findStaticVarHandle} (the field the JVM resolves by name and
 * type in the class, its superinterfaces, then its superclasses, and only when no class has several superinterfaces
 * that declare it), {@code MethodHandles#arrayElementVarHandle}, and the JDK's
 * {@code jdk.internal.invoke.MhUtil#findVarHandle} (its lookup's class is the caller's when the lookup is
 * {@code MethodHandles#lookup()} of the same method). A resolved access becomes the field or array element loads and
 * stores its access mode makes ({@link VarHandle.AccessMode}): every mode stores its last argument except the plain
 * loads, a compare-and-set never stores its expected value, and the loads and the exchanges and get-and forms return
 * the stored contents. A handle whose number of coordinates the call does not match is left out, as the call throws.
 *
 * <p>An access whose handle is not resolved and that moves a reference is recorded ({@link VarHandleSites}) and modelled
 * coarsely: its stored value flows into every reference field (an array's elements) of every object of its first
 * coordinate, and every such field flows to its result. An object of several such fields gathers these flows in two
 * summary pointers of its own, one the stored values flow into and on into every field, one every field flows into
 * and on to the results, so that its fields are linked once for all accesses instead of once per access and field;
 * the fields and results receive the same objects. An unresolved access without coordinates (a static field) has
 * no objects to bound the fields it may write, so the run is refused. Every reference access of {@code Unsafe}
 * ({@code jdk.internal.misc} and {@code sun.misc}; its offset is a number the analysis does not follow) is recorded
 * the same way and gets the same coarse model at its object argument, unless its offset is one of the following
 * (each soundness argument rests on the contract of {@code Unsafe}, under which an access is defined only with an
 * offset of the forms below on the object kind they were made for, and the results of any other use are undefined):
 * <ul>
 *   <li>A field offset: every definition of the offset is, through copies, a static final field every store of which
 *       in its class is, through copies, {@code objectFieldOffset} of a non-static reference field the analysis names
 *       (the {@code Field} of {@code Class#getDeclaredField} or {@code #getField} of a constant class and name, or the
 *       constant class and name of {@code objectFieldOffset(Class, String)}, which the JVM looks up among that class's
 *       own fields), or such a call in the method itself. The access then moves objects into or out of those fields of
 *       the objects of its first argument that are instances of a class declaring or inheriting them, and of no other
 *       field or object; it is not recorded. Sound: a static final field is stored only by its class's initializer,
 *       every store is followed, and an offset of a field is defined only on an instance of the field's class, which is
 *       among the object argument's objects whenever the analysis covers the run. An offset that is combined by
 *       arithmetic, or that has any other definition, is no field offset.</li>
 *   <li>An element offset: every definition of the offset is derived from {@code arrayBaseOffset}, through copies,
 *       casts, static final fields as above (every store derived), and arithmetic with one derived operand (the other
 *       may be anything, such as the scaled index), and no source is {@code objectFieldOffset} or
 *       {@code staticFieldOffset}; a definition of any other kind (a parameter, a literal, another call) may hold a
 *       field offset, and keeps the access coarse.
 *       The access then reaches only the elements of the arrays among its object's objects, as an element handle on a
 *       variable not declared as an array does; it is not recorded. Sound: an offset derived from an array's base
 *       offset addresses an element of an array of that class (base plus index times scale) and is defined on no
 *       other object.</li>
 *   <li>A pass-through: the access is made inside a method of {@code Unsafe} that is itself one of these reference
 *       accesses, passes that method's own object and offset parameters on unchanged, stores only the method's stored
 *       value (when the method stores) and loads only into a variable that the method returns, compares or hands to
 *       another such access as a value it does not store (when the method loads). Each call of the method is then
 *       modelled at its caller, as {@code sun.misc.Unsafe#staticFieldBase} is, so the access inside adds nothing and
 *       is not recorded. Sound: every call site whose method reference is such an access of {@code Unsafe} (a final
 *       class) is a site this plugin models, and the method's own flows are exactly the ones of that site's model.
 *       A call edge into the method from any other site (reflection, a method reference) turns the accesses inside it
 *       back into coarse, recorded accesses, for every context the method has and will have, and so does the method's
 *       being an entry method of the analysis.</li>
 *   <li>An updater pass-through: the access is made inside an instance method of the JDK's
 *       {@code AtomicReferenceFieldUpdater} implementation ({@code AtomicReferenceFieldUpdaterImpl}) that is one of the
 *       updater's own accesses ({@code get}, {@code set}, {@code lazySet}, {@code compareAndSet},
 *       {@code weakCompareAndSet}, {@code getAndSet}), passes that method's object parameter on unchanged, takes its
 *       offset only from a final instance field of the updater itself, stores only the method's stored value and loads
 *       only into a variable the method returns or compares. Each call of an updater access whose receiver is named is
 *       then modelled at its caller as the access of a field offset of the updater's field, so the access inside adds
 *       nothing and is not recorded. A receiver is named when every definition of it is, through copies and casts, a
 *       static final field every store of which in its class is named, or {@code newUpdater(Class, Class, String)} with
 *       a constant class and name that find a non-static reference field among that class's own fields (the field the
 *       implementation looks up with {@code getDeclaredField}). Sound: by the contract of {@code newUpdater} the updater
 *       it returns updates exactly that field of instances of that class, and a static final field holds only what its
 *       class's initializer stored (assumed, as for the offsets above: no {@code Unsafe} store through a static field
 *       base and no native code overwrites a static final field). Every other call edge into such a method turns the accesses inside it back into
 *       coarse, recorded accesses, as for a pass-through: a reflective call of an updater method (the edge comes from
 *       {@code Method#invoke}); an updater in a non-final or instance field, in an array, or passed as a value (a
 *       parameter, a call's result), whose call is not named; the updater's own {@code getAndUpdate} family, which
 *       calls {@code get} and {@code compareAndSet} on {@code this}; and a call through a method reference. A subclass
 *       of the updater other than the JDK's implementation is never named (it is not the result of {@code newUpdater})
 *       and its methods are analysed as written. The integer and long updaters move no reference and need no model.
 *       As for a pass-through, an updater method that is an entry of the analysis (reached without a call edge) turns
 *       its accesses coarse and recorded as well.</li>
 *   <li>A serialization field: the access is made inside an instance method of the JDK's
 *       {@code java.io.ObjectStreamClass$FieldReflector} and every definition of its offset is, through copies, an
 *       element of the reflector's own {@code readKeys} or {@code writeKeys} array loaded from {@code this}. The access
 *       then moves objects into or out of only the serializable reference fields of each object of its first argument:
 *       of the object's class and each of its superclasses that is {@code Serializable}, the non-static reference
 *       fields that class declares, without the transient ones unless the class declares a private static final
 *       {@code serialPersistentFields}; with one, those its entries name by name and type when the analysis reads its
 *       constant value from the class's static initialiser ({@link SerialPersistentFields}), else all of them (an
 *       empty array, as {@code ObjectStreamClass} itself declares, names none); an object of a class that is not
 *       serializable, or an array, has none. It is not
 *       recorded. Sound: the reflector's constructor (JDK 25) fills both private arrays only with
 *       {@code objectFieldOffset} of the {@code Field} of an {@code ObjectStreamField}, or with the invalid offset, and
 *       those fields are the descriptor's class's own serializable fields ({@code getDefaultSerialFields}: non-static,
 *       non-transient; {@code getDeclaredSerialFields}: non-static fields named by {@code serialPersistentFields}),
 *       matched by {@code matchFields} only to the local class descriptor's fields; a descriptor's class is
 *       {@code Serializable} or has no fields, and a field offset is defined only on an instance of the field's
 *       class. The store's value is type-checked by the JDK and each flow passes only what the field can hold. With
 *       option {@code serial-stores-deserializable} a store passes only what {@code ObjectInputStream#readObject0} can
 *       return ({@link DeserializableValues}). With option {@code serial-fills-created} a store fills only the objects the
 *       stream made ({@link StreamFilledObjects}).</li>
 * </ul>
 * The field and element offsets rest on the premise that a static final offset field holds only the values its own
 * class's stores give it: no code rewrites one through {@code Unsafe.putLong(staticFieldBase, staticFieldOffset, x)}
 * or JNI {@code SetStaticLongField}. A parameter of the method that holds the offset, or the {@code Field} of
 * {@code objectFieldOffset} or {@code staticFieldBase}, is of unknown source even when the method also assigns it, as
 * its value on entry is no definition the trace sees. The element offset further rests on the premise that the other
 * operand of its arithmetic, when it comes from a parameter, a non-final field or a call, carries no field offset: an
 * offset such as {@code ABASE + delta} with {@code delta = objectFieldOffset(f) - ABASE} computed elsewhere would
 * address a field, yet is taken as an element offset. The traces of one access stop after a bounded number of steps
 * and then keep the access coarse.
 * Every reached coarse access whose object argument's objects, summed over its contexts, pass 1k, 10k and 100k is
 * logged with its method, line, statement index and the elapsed seconds of the analysis.
 *
 * <p>Two further rules, each behind an option of the run ({@link CallGraphRun#UNSAFE_RULE_OPTIONS}), take no premise. With
 * {@code unsafe-compare-loads}, a load that stores nothing and whose result every use only compares by reference (or
 * that has no use) is left out: it moves no object anywhere. With {@code unsafe-array-elements}, an access whose object
 * argument the bytecode types as an array of references (by a parameter's declared type, or definitions that are a new
 * array, a cast, a field load or a call result of such a type) reaches only the elements of the arrays among its
 * objects and is not recorded: the verifier guarantees an array for every such object, an array has no reference slot
 * but its elements, and an offset defined on an array is an element offset. With {@code unsafe-sun-misc-offsets} (
 * premise field-offsets-have-a-field: every field offset that code outside the JDK obtains, from {@code sun.misc} or
 * {@code jdk.internal.misc} {@code Unsafe}, is of a field that has a {@code Field} object; its sites are pinned by
 * {@link UnsafeOffsetUses}), a coarse access of {@code sun.misc.Unsafe} reaches no field core reflection never returns
 * and no field of a record class, through summaries of its own ({@link #sunMiscVisible}).
 *
 * <p>With {@code unsafe-updater-fields} (no premise beyond the updater pass-through's own), an updater pass-through
 * access that turned coarse (a reflective call, an unnamed updater, an entry) reaches only the non-static volatile
 * reference fields of each object of its first argument, declared by the object's class or a superclass, and no array
 * element; a static field base keeps the coarse model. Its offset is one of the updater's own offset fields, which
 * {@link UpdaterOffsetFields} reads from the bytecode: stored only by the updater's constructor, with
 * {@code objectFieldOffset} of the {@code Field} that {@code getDeclaredField} returned on the updater's class after
 * {@code Modifier#isVolatile} of that field's modifiers held (JDK 25 also requires a reference type, and the
 * {@code accessCheck} before each access an instance of that class). Such an offset is defined only on an instance of
 * that class, where it addresses that volatile reference field; an array has none. When the bytecode does not have
 * that shape, the option stands down with a log line and the accesses stay coarse.
 *
 * <p>With {@code unsafe-unmodelled-at-site} (no premise), a call edge into a pass-through method ({@code Unsafe} or the
 * JDK's updater) from a site this plugin does not model no longer turns the accesses inside the method coarse in every
 * context the method has, when the edge is one of two kinds whose arguments the plugin reads at the site: a reflective
 * call edge of Tai-e's reflection model from {@code Method#invoke} with its arguments array, or a plain call edge (not
 * dynamic, not of kind other) whose method reference has the callee's own subsignature, such as a call on an updater
 * the analysis does not name. Instead the call is modelled where it is, in the edge's caller context, as the coarse
 * access of the method's own kind (the kind a modelled call of that method has): its object is the method's object
 * parameter and its stored value the method's last parameter, each a variable of the plugin's own fed as Tai-e feeds
 * that parameter from this site in this context (for a reflective edge the elements of the arrays the arguments
 * variable holds, now and later, filtered by the parameter's type, under {@code reflection-args-arity} only the arrays
 * of unknown or matching constant length; for a plain edge the site's argument); a loading method's contents flow to
 * the site's result. An updater method whose every inside access reaches only volatile fields
 * ({@code unsafe-updater-fields}) keeps that narrowing. Sound: a pass-through method moves exactly what a modelled
 * call of it moves on the objects its parameters receive, and in a context the objects this call passes are exactly
 * those its site passes there; the method's other callers are either modelled at their own sites or model the method
 * themselves. Any other edge (a method reference, a reflective call without an arguments array, another plugin's
 * edge) and an entry method still turn the method's accesses coarse as before.
 *
 * <p>A coarse {@code Unsafe} access inside an encapsulated member of the JDK ({@link #isEncapsulatedJdkMethod}: a method
 * of a class in a {@code java.} package whose class or own access is neither public nor protected, such as the field
 * accessors {@code java.lang.invoke.DirectMethodHandle$Holder#fieldAccess} and
 * {@code java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite#set} that only the JVM's handle linkage calls)
 * waits until a call the JVM may take reaches the member: a call edge from code, a lambda or a plugin's model,
 * the member's being an entry method, or a reflective call ({@code Method#invoke}, {@code Constructor#newInstance},
 * {@code Class#newInstance}) from a class of the member's own package or of a member whose {@code Method} or
 * {@code Constructor} object reached a call of {@code setAccessible} or {@code trySetAccessible} in a class of the JDK
 * (any named module or JDK package; read again at each phase's end). It is then recorded and coarse, with the objects
 * its object variable already holds. Until then it moves nothing and is listed apart ({@link VarHandleSites#encapsulated}).
 * Sound: core reflection checks the caller's access before it invokes a member that is not accessible to it, and only
 * a caller in the declaring module, or one the package is opened to, may make such a member accessible; no JDK module
 * opens a {@code java.} package to all modules, and the premise is that the client runs without {@code --add-opens} of
 * one, no code writes {@code AccessibleObject.override} directly ({@code Unsafe}, JNI), and the JVM's and JNI's own
 * calls into such a member (upcalls such as {@code MethodHandleNatives#linkCallSite}, which take no access check) reach
 * it as an entry or by a call edge of the analysis; the members whose accesses stay off at the end are logged by name
 * for that check. The JVM's handle linkage
 * itself ({@code MethodHandle#invokeBasic}, {@code linkTo*}) is no call edge of the analysis: a {@code VarHandle} access
 * is modelled at its call site, as above, and the invocation of a field getter or setter {@code MethodHandle} is not
 * modelled here, with or without this deferral. Under option {@code varhandle-references-linkage-only} (premise
 * varhandle-linkage-only, {@link VarHandleReferencesDoor}) a reflective edge ({@code Method#invoke}) into an access method of
 * {@code VarHandleReferences}, and the JDK {@code setAccessible} of its {@code Method}, activate nothing.
 *
 * <p>{@code Unsafe#staticFieldBase(Field)}, which ends in a native method, returns no object to the analysis, so each
 * reached call of it
 * returns a mock object instead, the static field base of the class that declares the field when every definition of
 * its argument is, through copies and casts, {@code Class#getDeclaredField} or {@code Class#getField} of a constant
 * class (and, for the inherited public field, a constant name). The coarse model reaches every reference static field
 * that class declares through such a base. A base whose class is not named this way moves an object into or out of a
 * field the analysis cannot name, so the run is refused when it reaches a reference access. The call inside
 * {@code sun.misc.Unsafe#staticFieldBase}, which only passes its parameter on, is left to the call of that method; as
 * for a pass-through, a call edge into that method from any other site (reflection, a method reference), or its being
 * an entry method, gives the call inside a base of its own. Its argument is a parameter, so its classes are those of
 * the {@code Field} objects the argument holds in any context ({@link FieldOwners}): the declaring class of the member
 * each one stands for, and of each member a lazy placeholder gets later. The set only grows, and each growth applies
 * the accesses that reached the base again. Sound: {@code jdk.internal.misc.Unsafe#staticFieldBase} returns the base
 * of the static fields of the field's declaring class, and a superset of classes only adds fields. A {@code Field}
 * object that is no member object (a copy {@code Field#copy} or a constructor of the JDK makes) stands for the classes
 * of the {@code Class} objects its field {@code Field#clazz} holds, which the constructor sets and only grow, and for
 * those of the {@code Field} objects its field {@code Field#root} holds, the member object a copy was made of
 * ({@link ClazzWatch}). A {@code Class} object that names no class (the reflection model's unknown class, which a
 * coarse access that writes every field of a {@code Field} object may store there) makes the base stand for every
 * class: the reference static fields of every class of the world, and one pointer for those of the classes outside it.
 * A primitive type's {@code Class} object adds no class, as such a class declares no field. At the fixpoint, such a
 * {@code Field} object that names no class at all (its {@code clazz} holds no {@code Class} object, its {@code root}
 * no {@code Field} object that names one) refuses the run as above. A call edge into {@code jdk.internal.misc.Unsafe#staticFieldBase} itself that this plugin
 * does not model gives the variable its call site returns into, in the caller's context, a base of its own with the
 * classes of the {@code Field} objects the method's parameter holds in any context: Tai-e passes the edge's argument
 * (for a reflective call the elements of its arguments array, of the parameter's type) into that parameter, so they
 * are a superset of the edge's own. Its being an entry refuses the run at once: its base comes from a native method,
 * so its result would hold nothing.
 * The one exception are the JDK's {@code Unsafe} field accessors of core reflection
 * ({@code jdk.internal.reflect.Unsafe*FieldAccessorImpl}, {@link #isReflectionFieldAccessor}): they perform the access
 * of a {@code Field#get} or {@code Field#set} call, which Tai-e's reflection model already moves at that call (into or
 * out of the static field the {@code Field} object names). Under that premise their base of an unnamed class moves
 * nothing, and its call is recorded like an unresolved access instead of refusing the run.
 */
public final class VarHandlePlugin implements Plugin {

    /** The access methods of a handle by name, from the JDK's own list of access modes. */
    private static final Map<String, Access> MODES = modes();

    private static final String VAR_HANDLE = VarHandle.class.getName();
    private static final String LOOKUP = MethodHandles.Lookup.class.getName();
    private static final String METHOD_HANDLES = MethodHandles.class.getName();
    private static final String MH_UTIL = "jdk.internal.invoke.MhUtil";
    private static final String UNSAFE = "jdk.internal.misc.Unsafe";
    private static final String SUN_UNSAFE = "sun.misc.Unsafe";
    private static final String STATIC_FIELD_BASE = "staticFieldBase";
    private static final String REFLECT_PACKAGE = "jdk.internal.reflect.";
    private static final String ACCESSOR_PREFIX = "Unsafe";
    private static final String ACCESSOR_SUFFIX = "FieldAccessorImpl";
    private static final String CLASS = Class.class.getName();
    private static final String GET_DECLARED_FIELD = "getDeclaredField";
    private static final String GET_FIELD = "getField";
    private static final String FIND_FIELD = "findVarHandle";
    private static final String FIND_STATIC_FIELD = "findStaticVarHandle";
    private static final String ARRAY_ELEMENT = "arrayElementVarHandle";
    private static final String LOOKUP_FACTORY = "lookup";
    private static final String OBJECT_FIELD_OFFSET = "objectFieldOffset";
    private static final String STATIC_FIELD_OFFSET = "staticFieldOffset";
    private static final String ARRAY_BASE_OFFSET = "arrayBaseOffset";
    private static final String REFERENCE_UPDATER = AtomicReferenceFieldUpdater.class.getName();
    private static final String REFERENCE_UPDATER_IMPL = REFERENCE_UPDATER + "$AtomicReferenceFieldUpdaterImpl";
    private static final String NEW_UPDATER = "newUpdater";
    private static final String SERIAL_REFLECTOR = "java.io.ObjectStreamClass$FieldReflector";
    private static final String SERIALIZABLE = Serializable.class.getName();
    private static final String SERIAL_PERSISTENT_FIELDS = "serialPersistentFields";
    private static final String JDK_JAVA_PREFIX = "java.";
    private static final String TAIE_REFLECTIVE_EDGE = "pascal.taie.analysis.pta.plugin.reflection.ReflectiveCallEdge";
    private static final String REFLECT_PACKAGE_PUBLIC = "java.lang.reflect.";
    private static final String REFLECT_FIELD = "java.lang.reflect.Field";

    /** Tai-e's option that passes the elements of a constant-length arguments array only to callees of that arity. */
    private static final String ARGS_ARITY = "reflection-args-arity";

    /** The length of an array whose allocation names no constant length (Tai-e's {@code ArityRelays}). */
    private static final int UNKNOWN_LENGTH = -1;

    /** The field of {@code java.lang.reflect.Field} that holds its declaring class (set by its constructor). */
    private static final String FIELD_CLAZZ = "clazz";

    /** The field of {@code java.lang.reflect.Field} that holds the root a copy was made of ({@code Field#copy}). */
    private static final String FIELD_ROOT = "root";

    private static final String REFLECT_METHOD = Method.class.getName();
    private static final String REFLECT_CONSTRUCTOR = Constructor.class.getName();
    private static final String SET_ACCESSIBLE = "setAccessible";
    private static final String TRY_SET_ACCESSIBLE = "trySetAccessible";

    /**
     * The package prefixes of the JDK's modules (besides {@code java.}), whose classes may open the JDK's encapsulated
     * members to reflection.
     */
    private static final List<String> JDK_PACKAGE_PREFIXES = List.of(
            JDK_JAVA_PREFIX,
            "javax.",
            "jdk.",
            "sun.",
            "com.sun.",
            "org.w3c.",
            "org.xml.",
            "org.ietf.",
            "org.jcp.",
            "netscape.",
            "apple.",
            "com.apple.");

    /** The fields of the serialization field reflector holding its {@code Unsafe} field offsets. */
    private static final Set<String> SERIAL_KEYS = Set.of("readKeys", "writeKeys");

    /** The reference accesses of an {@code AtomicReferenceFieldUpdater} by name, each taking the object first. */
    private static final Map<String, Access> UPDATER_ACCESSES = Map.of(
            "get", Access.LOAD,
            "set", Access.STORE,
            "lazySet", Access.STORE,
            "compareAndSet", Access.COMPARE_AND_SET,
            "weakCompareAndSet", Access.COMPARE_AND_SET,
            "getAndSet", Access.GET_AND_UPDATE);

    private static final System.Logger LOG = System.getLogger(VarHandlePlugin.class.getName());

    /** Where the pass-through diagnostics go, formatted: the plugin's logger at INFO unless a test diverts them. */
    private static volatile Consumer<String> diagnostics = VarHandlePlugin::logInfo;

    /** The sizes of a coarse access's object set, summed over its contexts, whose passing is logged (our own). */
    private static final long[] LOGGED_BASE_SIZES = {1_000L, 10_000L, 100_000L};

    /**
     * The parameters of {@code jdk.internal.misc.Unsafe} methods whose pointer flow in-edges are logged once, when the
     * parameter's points-to set in one context first exceeds {@link #WATCHED_LOG_SIZE} (a diagnostic): the object of
     * the seven pass-through methods a reflective edge activated in the full run, and the compared value of the native
     * access they call.
     */
    private static final Map<String, Integer> WATCHED_PARAMETERS = Map.of(
            "compareAndExchangeReferenceAcquire", 0,
            "compareAndExchangeReferenceRelease", 0,
            "weakCompareAndSetReference", 0,
            "weakCompareAndSetReferencePlain", 0,
            "weakCompareAndSetReferenceAcquire", 0,
            "weakCompareAndSetReferenceRelease", 0,
            "getReferenceOpaque", 0,
            "compareAndExchangeReference", 2);

    /** The system property that overrides {@link #WATCHED_LOG_SIZE} (tests use a small set). */
    static final String WATCHED_LOG_SIZE_PROPERTY = "mccallgraphs.watchedUnsafeParameterSize";

    /**
     * The size a watched parameter's points-to set must exceed before its in-edges are logged (our own
     * diagnostic threshold, not a client fact).
     */
    private static final long WATCHED_LOG_SIZE = 100_000L;

    /**
     * The steps (variables traced) after which the offset traces of one access give up and keep it coarse (our
     * own bound on the work of a trace, whose re-tracing on other paths may otherwise grow without limit).
     */
    private static final int MAX_TRACE_STEPS = 100_000;

    /** What an access does with its value arguments, which are the last ones, and its result. */
    enum Access {
        /** Returns the contents. */
        LOAD(0, false, true),
        /** Stores its one value. */
        STORE(1, true, false),
        /** Stores the second of its two values (the first is only compared). */
        COMPARE_AND_SET(2, true, false),
        /** Stores the second of its two values and returns the old contents. */
        COMPARE_AND_EXCHANGE(2, true, true),
        /** Stores its one value and returns the old contents. */
        GET_AND_UPDATE(1, true, true);

        private final int values;
        private final boolean stores;
        private final boolean loads;

        Access(final int values, final boolean stores, final boolean loads) {
            this.values = values;
            this.stores = stores;
            this.loads = loads;
        }
    }

    /** A resolved handle: a field, static or not, or the elements of arrays. */
    private sealed interface Handle permits FieldHandle, ElementHandle {

        /** The number of coordinates of the handle's accesses before their values. */
        int coordinates();
    }

    private record FieldHandle(JField field) implements Handle {
        @Override
        public int coordinates() {
            return this.field.isStatic() ? 0 : 1;
        }
    }

    private record ElementHandle(boolean reference) implements Handle {
        @Override
        public int coordinates() {
            return 2;
        }
    }

    /**
     * The coarse model of an access: its stored reference values, the variable it loads into, if any, and whether it
     * reaches only array elements (a resolved element handle on a variable not declared as an array).
     */
    record Coarse(Invoke site, List<Var> stored, @Nullable Var loaded, boolean elementsOnly) {}

    /** An {@code Unsafe} access of named instance fields: its stored reference values and the variable it loads into. */
    private record Precise(
            List<JField> fields, List<Var> stored, @Nullable Var loaded, Coarse fallback) {}

    /**
     * Whether a value is derived from {@code arrayBaseOffset}: yes, no, or not decided because the value was met again
     * while it is still open on the current path of definitions (a cycle).
     */
    private enum Derived {
        YES,
        NO,
        CYCLE
    }

    /**
     * One trace of {@link #elementDerived}: the variables on the current path of definitions with their depth, the
     * variables already decided, and the shallowest depth a cycle reached since the innermost open variable began. A
     * result is kept only when it is final: no, or decided without a cycle back to a variable still open above it.
     */
    private static final class DerivedTrace {
        private final Map<Var, Integer> path = new HashMap<>();
        private final Map<Var, Derived> decided = new HashMap<>();
        private int shallowest = Integer.MAX_VALUE;
    }

    /**
     * The static final fields whose stores are being traced, with their depth, and the shallowest depth a field met
     * again reached since the innermost open field began. A field decided while it depends on a field still open above
     * it is not cached, as its result holds only for that open field's trace.
     */
    private static final class FieldTrace {
        private final Map<JField, Integer> path = new HashMap<>();
        private int shallowest = Integer.MAX_VALUE;

        /** Puts a field on the path and returns its depth (for {@link #isFinal}). */
        private int open(final JField field) {
            final int depth = this.path.size();
            this.path.put(field, depth);
            return depth;
        }

        /** Whether the field opened at a depth was decided without a cycle back to a field open above it. */
        private boolean isFinal(final int depth) {
            return this.shallowest >= depth;
        }

        /** Closes a field and merges the cycles of its trace into the outer field's. */
        private void close(final JField field, final int outerShallowest) {
            this.path.remove(field);
            this.shallowest = Math.min(outerShallowest, this.shallowest);
        }

        /** Records a field met again while open, returning true, or returns false when it is not open. */
        private boolean metAgain(final JField field) {
            final Integer depth = this.path.get(field);
            if (depth == null) {
                return false;
            }
            this.shallowest = Math.min(this.shallowest, depth);
            return true;
        }

        /** Starts the trace of a newly opened field and returns the outer field's state for {@link #close}. */
        private int begin() {
            final int outer = this.shallowest;
            this.shallowest = Integer.MAX_VALUE;
            return outer;
        }
    }

    /**
     * The definitions and the using statements of each variable of a method, built once from its IR so that the
     * offset traces and the pass-through checks look a variable up instead of scanning every statement.
     */
    private static final class MethodIndex {
        private final Map<Var, List<DefinitionStmt<?, ?>>> definitions = new HashMap<>();
        private final Map<Var, List<Stmt>> uses = new HashMap<>();

        private MethodIndex(final IR ir) {
            for (final Stmt stmt : ir.getStmts()) {
                if (stmt instanceof DefinitionStmt<?, ?> definition && definition.getLValue() instanceof Var variable) {
                    this.definitions
                            .computeIfAbsent(variable, key -> new ArrayList<>())
                            .add(definition);
                }
                for (final RValue use : stmt.getUses()) {
                    if (use instanceof Var variable) {
                        this.uses
                                .computeIfAbsent(variable, key -> new ArrayList<>())
                                .add(stmt);
                    }
                }
            }
        }

        /** The statements defining a variable, in the method's order. */
        private List<DefinitionStmt<?, ?>> definitions(final Var variable) {
            return this.definitions.getOrDefault(variable, List.of());
        }

        /** The statements using a variable (a statement using it twice is listed twice). */
        private List<Stmt> uses(final Var variable) {
            return this.uses.getOrDefault(variable, List.of());
        }
    }

    /** An {@code Unsafe} access inside a method of {@code Unsafe} that only passes the method's object and offset on. */
    private record PassThrough(Invoke site, List<Var> arguments, Access access) {}

    /** A call site and a pass-through method an unmodelled edge from it reaches (option unsafe-unmodelled-at-site). */
    private record SiteCallee(Invoke site, JMethod callee) {}

    /**
     * The coarse access of an unmodelled edge into a pass-through method, modelled at the edge's call site: the
     * plugin's own variables standing for the method's object parameter and its stored value (null when the method
     * stores no reference), and the caller contexts whose arguments already feed them.
     */
    private record SiteModel(
            Invoke site,
            JMethod callee,
            Var object,
            @Nullable Var value,
            Set<Context> fed) {}

    /**
     * The accesses on one variable (their first argument), and the objects its points-to sets brought, summed over its
     * contexts, with how many of {@link #LOGGED_BASE_SIZES} they passed.
     */
    private static final class Accesses {
        private final List<Coarse> coarse = new ArrayList<>();
        private final List<Precise> precise = new ArrayList<>();
        private final List<Coarse> serial = new ArrayList<>();

        /** The accesses inside the JDK's updater that reach only volatile fields (unsafe-updater-fields). */
        private final List<Coarse> updater = new ArrayList<>();

        /** The static field bases whose classes are those of the {@code Field} objects this variable holds. */
        private final List<StaticBase> fieldOf = new ArrayList<>(0);

        /** The {@code Field} lookups whose receiver or name this variable is (option {@code unsafe-offset-universe}). */
        private final List<Invoke> fieldLookups = new ArrayList<>(0);

        private long objects;
        private int logged;
    }

    /**
     * Where the values of an {@code Unsafe} offset come from: the named instance fields of {@code objectFieldOffset},
     * {@code arrayBaseOffset}, an offset of an unnamed or static field, arithmetic, or any other definition.
     */
    private static final class OffsetSources {
        private final Set<JField> fields = new LinkedHashSet<>();
        private boolean elementBase;
        private boolean otherField;
        private boolean combined;
        private boolean unknown;

        /** Whether a trace stopped at {@link #MAX_TRACE_STEPS}: the sources may then lack any field offset. */
        private boolean exhausted;

        private void add(final OffsetSources other) {
            this.fields.addAll(other.fields);
            this.elementBase |= other.elementBase;
            this.otherField |= other.otherField;
            this.combined |= other.combined;
            this.unknown |= other.unknown;
            this.exhausted |= other.exhausted;
        }

        /** The fields of a field offset (named non-static reference fields only, nothing else), or null. */
        private @Nullable List<JField> preciseFields() {
            if (this.exhausted
                    || this.unknown
                    || this.combined
                    || this.elementBase
                    || this.otherField
                    || this.fields.isEmpty()) {
                return null;
            }
            for (final JField field : this.fields) {
                if (field.isStatic() || !(field.getType() instanceof ReferenceType)) {
                    return null;
                }
            }
            return List.copyOf(this.fields);
        }

        /**
         * Whether no source is an offset of a field ({@code objectFieldOffset} or {@code staticFieldOffset}); never
         * after an exhausted trace, which may have missed one.
         */
        private boolean hasNoFieldSource() {
            return !this.exhausted && !this.otherField && this.fields.isEmpty();
        }

        private static OffsetSources unknown() {
            final OffsetSources sources = new OffsetSources();
            sources.unknown = true;
            return sources;
        }
    }

    /** The field an {@code AtomicReferenceFieldUpdater} updates, or null when the analysis cannot name it. */
    private record NamedUpdater(@Nullable JField field) {}

    private static final NamedUpdater UNNAMED_UPDATER = new NamedUpdater(null);

    /** The outcome of resolving a handle: its handles, or null when it is not resolved. */
    private record Resolution(@Nullable List<Handle> handles) {}

    private static final Resolution UNRESOLVED = new Resolution(null);

    /** The descriptor of the mock object a call of {@code Unsafe#staticFieldBase} returns. */
    private static final Descriptor STATIC_BASE = () -> "UnsafeStaticFieldBase";

    /** The descriptor of an object's pointer of every object the coarse accesses store into it. */
    private static final PointerDescriptor STORED_SUMMARY = () -> "CoarseStoredSummary";

    /** The descriptor of an object's pointer of every object its fields hold, which the coarse accesses load. */
    private static final PointerDescriptor LOADED_SUMMARY = () -> "CoarseLoadedSummary";

    /** The stored summary of the {@code sun.misc.Unsafe} accesses (option {@code unsafe-sun-misc-offsets}). */
    private static final PointerDescriptor SUN_MISC_STORED_SUMMARY = () -> "CoarseSunMiscStoredSummary";

    /** The name of premise static-final-own-stores ({@link #takesStores}), which has no option: it is always taken. */
    static final String STATIC_FINAL_STORES = "static-final-own-stores";

    /** The name of the premise that no {@code java.} package is opened at the start of the program: always taken. */
    static final String CLOSED_PACKAGES = "java-packages-closed";

    /** The premises this plugin takes without an option; each has a line in the key of a run ({@link CallGraphRun}). */
    static final List<String> PREMISES = List.of(CLOSED_PACKAGES, STATIC_FINAL_STORES);

    /** The loaded summary of the {@code sun.misc.Unsafe} accesses (option {@code unsafe-sun-misc-offsets}). */
    private static final PointerDescriptor SUN_MISC_LOADED_SUMMARY = () -> "CoarseSunMiscLoadedSummary";

    /** The stored summary of the {@code sun.misc.Unsafe} accesses (option {@code unsafe-offset-universe}). */
    private static final PointerDescriptor UNIVERSE_STORED_SUMMARY = () -> "CoarseUniverseStoredSummary";

    /** The loaded summary of the {@code sun.misc.Unsafe} accesses (option {@code unsafe-offset-universe}). */
    private static final PointerDescriptor UNIVERSE_LOADED_SUMMARY = () -> "CoarseUniverseLoadedSummary";

    /** The descriptor of a {@code Field} of a class the analysis cannot name (option {@code unsafe-offset-universe}). */
    private static final Descriptor UNKNOWN_FIELD = () -> "UnknownClassField";

    /** The descriptor of the array of {@link #UNKNOWN_FIELD} an array lookup returns. */
    private static final Descriptor UNKNOWN_FIELDS = () -> "UnknownClassFields";

    /** The log line of option {@code unsafe-offset-universe} standing down. */
    private static final String UNIVERSE_STANDS_DOWN = "unsafe-offset-universe stands down: {0}";

    /** The {@code Field} lookups of {@code Class}. */
    private static final Set<String> FIELD_LOOKUPS =
            Set.of("getDeclaredFields", "getFields", GET_DECLARED_FIELD, GET_FIELD);

    /** The offset methods of {@code Unsafe} whose fields form the universe of option {@code unsafe-offset-universe}. */
    private static final Set<String> OFFSET_METHODS =
            Set.of(OBJECT_FIELD_OFFSET, STATIC_FIELD_OFFSET, STATIC_FIELD_BASE);

    /**
     * The descriptor of the one pointer that stands for the static fields of the classes outside the analysed world,
     * which a static field base of every class reaches too.
     */
    private static final PointerDescriptor OUTSIDE_STATICS = () -> "UnsafeStaticFieldsOutsideTheWorld";

    /**
     * A call of {@code Unsafe#staticFieldBase}: the variable it returns into, its mock object, and the classes whose
     * static fields the base may stand for, or null when the analysis cannot name them; for a call whose argument is
     * a parameter of a method of {@code Unsafe} reached without a modelled call, {@code open} instead.
     */
    private record StaticBase(
            Invoke site,
            Var result,
            Obj base,
            @Nullable List<JClass> owners,
            @Nullable FieldOwners open) {}

    /**
     * The classes of a static field base whose {@code Field} argument is a parameter of a method of {@code Unsafe}
     * reached without a modelled call: the declaring classes of the {@code Field} objects the argument holds in any
     * context, which only grow, the coarse accesses applied to the base so far (applied again when they grow), and
     * the text of the first object the argument holds that names no member, if any. Once a {@code Class} object that
     * names no class reaches it, it stands for every class ({@code everyClass}, {@link #standForEveryClass}).
     */
    private static final class FieldOwners {
        private final Set<JClass> owners = new LinkedHashSet<>();
        private final Set<Applied> applied = new LinkedHashSet<>();
        private @Nullable String unresolved;
        private boolean everyClass;
    }

    /**
     * A {@code Field} object that is no member object, held by the argument of open static field bases: the variables
     * its fields {@code Field#clazz} and {@code Field#root} flow into (pointer flow edges, so they only grow; no root
     * variable on a JDK without that field), and those bases.
     */
    private record ClazzWatch(
            CSObj field, Var clazz, @Nullable Var root, List<StaticBase> sites) {}

    /** Coarse accesses of a variable in a context applied to one object, a static field base. */
    private record Applied(Context context, CSObj object, List<Coarse> accesses) {}

    /**
     * The universe of option {@code unsafe-offset-universe}. Under premise field-offsets-have-a-field and its pin
     * ({@link UnsafeOffsetUses}), every field offset that code outside the JDK obtains is of a field that has a
     * {@code Field} object, from a call of {@code sun.misc.Unsafe} with only a {@code Field} parameter or from a site
     * read by hand ({@code jdk.internal.misc.Unsafe} with a {@code Field}, or JOML's {@code (java.nio.Buffer,
     * "address")}, a primitive field). The fields a reached offset call obtains offsets of are read from the bytecode
     * only ({@link #universeOffsetCall}): the row of its method, whose fields were derived from the class files and
     * whose code the pin checked, or the call's own constants. The objects the call's argument holds are never read for
     * them: the analysed JDK's reflection merges {@code Field} copies that name no member into every {@code Field}
     * variable. An offset is defined only on an instance of its field's class, where it addresses that field, so a
     * coarse {@code sun.misc.Unsafe} access on an object that is no array reaches only the fields of the universe; on an
     * array only its elements (kept as without the rule). A reflective call of an offset method passes no argument the
     * analysis follows: its name is a string constant (read by hand, none obtains an offset) or built at run time,
     * which the pin does not see either. A reached offset call that neither a row nor its constants name makes the rule
     * stand down.
     */
    private static final class OffsetUniverse {
        /** The instance reference fields of the universe. */
        private final Set<JField> fields = new HashSet<>();

        /** The objects coarse accesses were applied on through the universe, by their class. */
        private final Map<JClass, List<CSObj>> summarised = new HashMap<>();

        /** The objects with a universe stored summary. */
        private final Set<CSObj> stored = new HashSet<>();

        /** The objects with a universe loaded summary. */
        private final Set<CSObj> loaded = new HashSet<>();

        /**
         * The coarse accesses applied on an object while none of its visible fields was in the universe, by object:
         * such an object gets no summary until a field of it is linked (one that joins the universe, or every field at
         * stand-down); then the accesses are applied through its summaries and the list is emptied
         * ({@link #linkUniverse}). The key stays: it marks the object as registered in {@link #summarised}.
         */
        private final Map<CSObj, List<Deferred>> deferred = new HashMap<>();

        /** The lookups in a context whose result holds a {@code Field} of a class the analysis cannot name. */
        private final Set<LookupInContext> marked = new HashSet<>();

        /** The fields the read offset sites name, by method key ({@link UnsafeOffsetUses#namedFields}). */
        private final Map<String, List<String>> pinned;

        /**
         * The resolved fields of {@link #pinned} by method, resolved once: empty when the method has no row or a named
         * owner or field is not in the world.
         */
        private final Map<JMethod, Optional<List<JField>>> resolved = new HashMap<>();

        /** The methods whose pinned fields joined the universe, so a later offset call there adds nothing again. */
        private final Set<JMethod> pinnedAdded = new HashSet<>();

        /**
         * The typed stored summaries by object (option {@code unsafe-universe-typed-summaries}), for the objects of
         * {@link #stored}; empty without the option.
         */
        private final Map<CSObj, TypedStored> typed = new HashMap<>();

        private OffsetUniverse(final Map<String, List<String>> pinned) {
            this.pinned = pinned;
        }
    }

    /** A {@code Field} lookup of {@code Class} in a context. */
    private record LookupInContext(Invoke lookup, Context context) {}

    /** Coarse accesses (none of the elements only) applied in a context on an object with no universe field yet. */
    private record Deferred(Context context, List<Coarse> accesses) {}

    /**
     * The universe stored summaries of one object with option {@code unsafe-universe-typed-summaries}: the stored values
     * in their contexts so far, and one summary per declared type of the object's linked universe fields, each linked
     * into the fields of its type and taking every stored value through that type's filter ({@link #storeTyped}).
     */
    private static final class TypedStored {
        /** The stored values in their contexts, in the order they were first applied. */
        private final Set<Pointer> sources = new LinkedHashSet<>();

        /** The summaries by the declared type of the fields linked to them, in the order they were made. */
        private final Map<Type, Pointer> summaries = new LinkedHashMap<>();
    }

    private @Nullable Solver solver;
    private final VarHandleSites sites = new VarHandleSites();
    private final Map<JMethod, List<Stmt>> generated = new HashMap<>();
    private final Map<Var, Accesses> accessesByBase = new HashMap<>();
    private final Map<JField, Resolution> fields = new HashMap<>();
    private final Map<JField, OffsetSources> offsetFields = new HashMap<>();
    private final Map<JField, Derived> elementFields = new HashMap<>();
    private final FieldTrace offsetFieldTrace = new FieldTrace();
    private final FieldTrace elementFieldTrace = new FieldTrace();
    private final Map<JMethod, List<PassThrough>> passThroughs = new HashMap<>();
    private final Map<JMethod, MethodIndex> indexes = new HashMap<>();
    private int traceSteps;
    private final Set<JMethod> unmodelledCallees = new HashSet<>();
    private final Map<JField, NamedUpdater> updaterFields = new HashMap<>();
    private final Set<Invoke> namedUpdaterCalls = new HashSet<>();
    private int namedUpdaterSites;
    private int unnamedUpdaterSites;
    private int updaterPassThroughSites;
    private long started;
    private int preciseSites;
    private int elementSites;

    /** Option {@code unsafe-compare-loads} ({@link CallGraphRun#UNSAFE_COMPARE_LOADS_OPTION}), read at the start. */
    private boolean compareLoads;

    /** Option {@code unsafe-array-elements} ({@link CallGraphRun#UNSAFE_ARRAY_ELEMENTS_OPTION}), read at the start. */
    private boolean arrayElements;

    /**
     * Option {@code unsafe-skip-nonfunctional-arrays} ({@link CallGraphRun#UNSAFE_SKIP_NONFUNCTIONAL_ARRAYS_OPTION}),
     * read at the start ({@link #reachesElements}).
     */
    private boolean skipNonFunctionalArrays;

    /**
     * Option {@code serial-fields-closure} ({@link CallGraphRun#SERIAL_FIELDS_CLOSURE_OPTION}), read at the start
     * ({@link SerialPersistentFields#read}).
     */
    private boolean serialFieldsClosure;

    /**
     * Option {@code serial-stores-deserializable} ({@link CallGraphRun#SERIAL_STORES_DESERIALIZABLE_OPTION}), read at
     * the start: the filter of the values the serialization field reflector stores, or null when the option is off.
     */
    private @Nullable DeserializableValues deserializable;

    /**
     * Option {@code serial-fills-created} ({@link CallGraphRun#SERIAL_FILLS_CREATED_OPTION}), read at the start: the
     * objects the serialization field reflector may fill, or null when the option is off.
     */
    private @Nullable SerialFills fills;

    /** With {@link #fills}: the reached calls whose result a stream decides, else null. */
    private @Nullable StreamOpenCalls streamCalls;

    /**
     * Option {@code unsafe-universe-typed-summaries} ({@link CallGraphRun#UNSAFE_UNIVERSE_TYPED_SUMMARIES_OPTION}), read
     * at the start ({@link #storeTyped}).
     */
    private boolean typedUniverseSummaries;

    /**
     * Option {@code unsafe-updater-fields} ({@link CallGraphRun#UNSAFE_UPDATER_FIELDS_OPTION}), read at the start: the
     * offset fields of the JDK's updater implementation ({@link UpdaterOffsetFields}), or null when the option is off
     * or stands down.
     */
    private @Nullable Set<JField> updaterOffsets;

    private int updaterFieldSites;

    /**
     * Option {@code unsafe-unmodelled-at-site} ({@link CallGraphRun#UNSAFE_UNMODELLED_AT_SITE_OPTION}), read at the
     * start.
     */
    private boolean unmodelledAtSite;

    /** Whether Tai-e's option {@code reflection-args-arity} is on (read at the start with that option). */
    private boolean argumentsArity;

    /** The site models of unmodelled edges into pass-through methods (option unsafe-unmodelled-at-site). */
    private final Map<SiteCallee, SiteModel> siteModels = new HashMap<>();

    /** The site models fed from the arrays an arguments variable holds in a context, now and later. */
    private final Map<CSVar, List<SiteModel>> siteArguments = new HashMap<>();

    private final Map<JClass, List<JField>> volatileFields = new HashMap<>();
    private int comparedLoadSites;
    private int arrayTypedSites;
    private int coarseUnsafeSites;
    private int passThroughSites;
    private int activatedPassThroughs;
    private int reflectivelyActivatedPassThroughs;
    private int otherwiseActivatedPassThroughs;

    /** The size a watched parameter must exceed ({@link #WATCHED_LOG_SIZE} unless overridden). */
    private final long watchedLogSize = Long.getLong(WATCHED_LOG_SIZE_PROPERTY, WATCHED_LOG_SIZE);

    /** The methods whose watched parameter was registered ({@link #WATCHED_PARAMETERS}), each once. */
    private final Set<JMethod> watchedMethods = new HashSet<>();

    /** The watched parameters not logged yet, in the first {@link #watchedCount} slots. */
    private final Var[] watched = new Var[WATCHED_PARAMETERS.size()];

    private int watchedCount;
    private final Map<JClass, List<JField>> referenceFields = new HashMap<>();
    private final Map<JClass, List<JField>> staticReferenceFields = new HashMap<>();
    private final Map<JClass, List<JField>> serialFields = new HashMap<>();
    private final Map<JField, Optional<List<SerialPersistentFields.Entry>>> persistentEntries = new HashMap<>();
    private int serialSites;
    private final Map<JMethod, List<StaticBase>> staticBases = new HashMap<>();
    /** The calls inside {@code sun.misc.Unsafe#staticFieldBase}, left to the method's callers until it is activated. */
    private final Map<JMethod, List<Invoke>> deferredStaticBases = new HashMap<>();

    /** The coarse accesses inside encapsulated members of the JDK, left until a call the JVM may take reaches them. */
    private final Map<JMethod, List<PassThrough>> encapsulated = new HashMap<>();

    /** The encapsulated members of the JDK whose coarse accesses are active (reached by a call the JVM may take). */
    private final Set<JMethod> activeEncapsulated = new HashSet<>();

    /** The encapsulated members of the JDK reached only by reflective calls from outside their package so far. */
    private final Set<JMethod> reflectivelyReached = new HashSet<>();

    /** The receivers of the JDK's calls of {@code setAccessible} and {@code trySetAccessible}. */
    private final Set<Var> accessibleReceivers = new HashSet<>();

    /** The arrays of the JDK's calls of {@code AccessibleObject.setAccessible(AccessibleObject[], boolean)}. */
    private final Set<Var> accessibleArrays = new HashSet<>();

    private int encapsulatedSites;
    private int activatedEncapsulated;

    /**
     * Option {@code varhandle-references-linkage-only} ({@link VarHandleReferencesDoor}, premise varhandle-linkage-only), read at
     * the start and false when it stands down: a reflective edge ({@code Method#invoke}) into an access method of
     * {@code VarHandleReferences}, and a JDK {@code setAccessible} its {@code Method} reached, activate nothing.
     */
    private boolean referencesLinkageOnly;

    /** The reflective call edges into {@code VarHandleReferences} access methods that the option left without effect. */
    private int deadReflectiveEdges;

    private final Map<Obj, StaticBase> bases = new HashMap<>();

    /** The static field bases of the call sites of unmodelled edges into the JDK's own {@code staticFieldBase}. */
    private final Map<Invoke, StaticBase> edgeStaticBases = new HashMap<>();

    /** The watches of the {@code Field} objects that are no member objects, by object and by watching variable. */
    private final Map<CSObj, ClazzWatch> clazzWatches = new HashMap<>();

    private final Map<Var, ClazzWatch> clazzWatchesByVar = new HashMap<>();

    /** The classes of the world that declare a reference static field, once a base stands for every class. */
    private @Nullable List<JClass> staticReferenceClasses;

    private final Set<CSObj> storedSummaries = new HashSet<>();
    private final Set<CSObj> loadedSummaries = new HashSet<>();
    private final Set<CSObj> sunMiscStoredSummaries = new HashSet<>();
    private final Set<CSObj> sunMiscLoadedSummaries = new HashSet<>();

    /**
     * The fields core reflection never returns, under option {@code unsafe-sun-misc-offsets}; null when it is off.
     */
    private @Nullable JdkMemberFilter sunMiscFilter;

    /** The offset universe of option {@code unsafe-offset-universe}, or null when it is off or stands down. */
    private @Nullable OffsetUniverse universe;

    /** By call of {@code sun.misc.Unsafe} with an unknown offset the types of the objects it reached ({@link #tellHidden}). */
    private final Map<Invoke, Set<Type>> sunMiscTypes = new LinkedHashMap<>();

    /** Whether {@link #onStart} ran (it reads the options). */
    private boolean pluginStarted;

    /** The offset calls and {@code Field} lookups met before {@link #onStart}, registered there. */
    private final List<Invoke> beforeStart = new ArrayList<>();

    /** Shares the summaries of objects of one unified base ({@link UnifiedSummaries#PROPERTY}), or null when off. */
    private final @Nullable UnifiedSummaries unified = UnifiedSummaries.configured();

    /**
     * The packages of the analysed JDK image under option {@code jdk-caller-by-origin}, which then alone decide whether
     * a class is the JDK's ({@link #isJdkCaller}); null when the option is off. Read when the analysis creates the
     * plugin, as statements may arrive before {@link #onStart}.
     */
    private final @Nullable JdkImagePackages jdkImage =
            CallGraphRun.unsafeRules().contains(CallGraphRun.JDK_CALLER_BY_ORIGIN_OPTION)
                    ? JdkImagePackages.read()
                    : null;

    /** Where each store into an instance field is reported ({@link FinalFieldWrites}); set at the start. */
    private @Nullable FinalFieldWrites writes;

    /** Creates the plugin; the analysis instantiates it by name. */
    public VarHandlePlugin() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        // The entry methods' statements arrive before this plugin's start.
        this.streamCalls = CallGraphRun.unsafeRules().contains(CallGraphRun.SERIAL_FILLS_CREATED_OPTION)
                ? new StreamOpenCalls(solver)
                : null;
    }

    @Override
    public void onStart() {
        final Solver current = CallGraphDump.require(this.solver);
        current.getResult().storeResult(VarHandleSites.KEY, this.sites);
        this.writes = FinalFieldWrites.of(current);
        this.started = System.nanoTime();
        final List<String> rules = CallGraphRun.unsafeRules();
        this.compareLoads = rules.contains(CallGraphRun.UNSAFE_COMPARE_LOADS_OPTION);
        this.arrayElements = rules.contains(CallGraphRun.UNSAFE_ARRAY_ELEMENTS_OPTION);
        this.skipNonFunctionalArrays = rules.contains(CallGraphRun.UNSAFE_SKIP_NONFUNCTIONAL_ARRAYS_OPTION);
        this.serialFieldsClosure = rules.contains(CallGraphRun.SERIAL_FIELDS_CLOSURE_OPTION);
        this.deserializable = deserializableValues(current, rules);
        this.fills = rules.contains(CallGraphRun.SERIAL_FILLS_CREATED_OPTION)
                ? new SerialFills(
                        current,
                        this::fillSerial,
                        type -> !this.serialFields(type, current).isEmpty())
                : null;
        this.typedUniverseSummaries = rules.contains(CallGraphRun.UNSAFE_UNIVERSE_TYPED_SUMMARIES_OPTION);
        this.sunMiscFilter = rules.contains(CallGraphRun.UNSAFE_SUN_MISC_OFFSETS_OPTION)
                ? JdkMemberFilter.of(current.getHierarchy())
                : null;
        if (rules.contains(CallGraphRun.UNSAFE_UPDATER_FIELDS_OPTION)) {
            final UpdaterOffsetFields.Result read = UpdaterOffsetFields.read(current.getHierarchy());
            if (read.mismatch() == null) {
                this.updaterOffsets = read.fields();
            } else {
                diagnose("unsafe-updater-fields stands down: {0}", read.mismatch());
            }
        }
        this.referencesLinkageOnly = this.referencesLinkageOnly(current, rules);
        this.unmodelledAtSite = rules.contains(CallGraphRun.UNSAFE_UNMODELLED_AT_SITE_OPTION);
        this.argumentsArity = this.unmodelledAtSite
                && current.getOptions().has(ARGS_ARITY)
                && current.getOptions().getBoolean(ARGS_ARITY);
        if (rules.contains(CallGraphRun.UNSAFE_OFFSET_UNIVERSE_OPTION)) {
            this.startUniverse();
        }
        this.pluginStarted = true;
        for (final Invoke invoke : this.beforeStart) {
            this.universeStmt(invoke, (InvokeInstanceExp) invoke.getInvokeExp(), invoke.getContainer());
        }
        this.beforeStart.clear();
    }

    /**
     * Whether a coarse access is one of {@code sun.misc.Unsafe}: its call is on that class, or it is made inside a method
     * of that class (an activated pass-through, which only passes on the offset its caller gave).
     */
    private static boolean isSunMisc(final Coarse access) {
        return access.site().getMethodRef().getDeclaringClass().getName().equals(SUN_UNSAFE)
                || access.site().getContainer().getDeclaringClass().getName().equals(SUN_UNSAFE);
    }

    /**
     * The contents a {@code sun.misc.Unsafe} access may reach (option {@code unsafe-sun-misc-offsets}). Premise
     * field-offsets-have-a-field: every field offset that code outside the JDK obtains, from {@code sun.misc} or {@code jdk.internal.misc}
     * {@code Unsafe}, is of a field that has a {@code Field} object ({@code objectFieldOffset(Field)}, also
     * {@code staticFieldOffset(Field)} and {@code staticFieldBase(Field)}, or JOML's
     * {@code (java.nio.Buffer, "address")}), so such an access reaches no field core reflection never returns
     * ({@link JdkMemberFilter}, {@code Reflection.fieldFilterMap}). The fields of record classes are left out too:
     * {@code sun.misc.Unsafe}'s {@code objectFieldOffset}, {@code staticFieldOffset} and {@code staticFieldBase} refuse
     * them, but {@code jdk.internal.misc.Unsafe}'s do not, so this part rests on the pin, not on the premise: the run is
     * refused unless every offset site of {@code jdk.internal.misc.Unsafe} in the analysed jars, and every other site
     * not of the accepted form, was read by hand with its code ({@link UnsafeOffsetUses}), and the read ones obtain no
     * offset of a record field. Hidden classes, which {@code sun.misc.Unsafe} refuses too, are not in the analysed
     * world. Array elements are kept.
     */
    private List<Pointer> sunMiscVisible(final List<Pointer> contents) {
        final JdkMemberFilter filter = Objects.requireNonNull(this.sunMiscFilter);
        final List<Pointer> visible = new ArrayList<>(contents.size());
        for (final Pointer target : contents) {
            final @Nullable JField field = switch (target) {
                case InstanceField instance -> instance.getField();
                case StaticField staticField -> staticField.getField();
                default -> null;
            };
            if (field == null || !(filter.hides(field) || isRecord(field.getDeclaringClass()))) {
                visible.add(target);
            }
        }
        return visible;
    }

    /**
     * Tells the fields premise field-offsets-have-a-field keeps from some {@code sun.misc.Unsafe} accesses: once per call and class of an
     * object, as all objects of a class have the same fields; at each visit of a static field base, whose classes may
     * grow. An object whose accesses go through the universe is remembered: which fields stay out of the universe is
     * known at the end ({@link #tellOutsideUniverse}).
     */
    private void tellHidden(
            final Type type, final boolean plain, final List<Pointer> contents, final List<Coarse> accesses) {
        List<JField> hidden = null;
        for (final Coarse access : accesses) {
            if (access.elementsOnly()
                    || (plain
                            && !this.sunMiscTypes
                                    .computeIfAbsent(access.site(), site -> new LinkedHashSet<>())
                                    .add(type))) {
                continue;
            }
            if (hidden == null) {
                final Set<Pointer> visible = new HashSet<>(this.sunMiscVisible(contents));
                hidden = contents.stream()
                        .filter(target -> !visible.contains(target))
                        .map(VarHandlePlugin::fieldOf)
                        .toList();
            }
            for (final JField field : hidden) {
                CallGraphDump.require(this.solver)
                        .getLeftOut()
                        .add(CallGraphRun.UNSAFE_SUN_MISC_OFFSETS_OPTION, access.site(), field);
            }
        }
    }

    /** Tells the visible fields no offset of which is obtained anywhere, by call; read when the universe is complete. */
    private void tellOutsideUniverse(final OffsetUniverse offsets) {
        final JdkMemberFilter filter = Objects.requireNonNull(this.sunMiscFilter);
        final Map<Type, List<JField>> outside = new HashMap<>();
        this.sunMiscTypes.forEach((site, types) -> {
            for (final Type type : types) {
                if (type instanceof ClassType reached) {
                    for (final JField field : outside.computeIfAbsent(
                            type,
                            key -> fields(reached.getJClass()).stream()
                                    .filter(field -> !offsets.fields.contains(field)
                                            && !filter.hides(field)
                                            && !isRecord(field.getDeclaringClass()))
                                    .toList())) {
                        CallGraphDump.require(this.solver)
                                .getLeftOut()
                                .add(CallGraphRun.UNSAFE_OFFSET_UNIVERSE_OPTION, site, field);
                    }
                }
            }
        });
    }

    /** The field a content of an object or of a static field base stands for. */
    private static JField fieldOf(final Pointer content) {
        return switch (content) {
            case InstanceField instance -> instance.getField();
            case StaticField staticField -> staticField.getField();
            default -> throw new IllegalArgumentException("no field: " + content);
        };
    }

    private static boolean isRecord(final JClass type) {
        final JClass superClass = type.getSuperClass();
        return superClass != null && superClass.getName().equals(Record.class.getName());
    }

    /**
     * Registers a reached offset call of {@code Unsafe} with option {@code unsafe-offset-universe}
     * ({@code objectFieldOffset}, {@code staticFieldOffset} and {@code staticFieldBase} of {@code sun.misc.Unsafe}
     * anywhere, and of {@code jdk.internal.misc.Unsafe} in a class outside the JDK): its fields join the universe, read
     * from the bytecode only, never from the objects its argument holds (the analysed JDK's reflection hands every
     * {@code Field} variable copies that name no member). They are the fields the row of the call's method
     * names ({@link #pinnedFields}), which the pin checked against the method's code, and the fields the call's own
     * constants name ({@link #offsetFields}: a constant class and name, or a {@code Field} variable whose every
     * definition is a lookup of a constant class and name), both when both name some. A call with neither makes the
     * rule stand down; with the option the pin refuses a run with an offset call that names its field by no constants
     * in a method without a row that names fields. Offsets the JDK obtains from {@code jdk.internal.misc.Unsafe} for
     * itself are none of the offsets of the premise.
     */
    private void universeOffsetCall(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        if (!OFFSET_METHODS.contains(call.getMethodRef().getName())
                || (!call.getMethodRef().getDeclaringClass().getName().equals(SUN_UNSAFE)
                        && this.isJdkCaller(container.getDeclaringClass()))) {
            return;
        }
        final OffsetUniverse offsets = Objects.requireNonNull(this.universe, "checked by universeStmt");
        final List<JField> pinned = this.pinnedFields(container);
        if (pinned != null && offsets.pinnedAdded.add(container)) {
            pinned.forEach(this::addToUniverse);
        }
        final List<JField> constants = offsetFields(call.getArgs(), container);
        if (constants != null) {
            constants.forEach(this::addToUniverse);
        } else if (pinned == null) {
            this.standDown(site(invoke) + " obtains an offset of a field that neither its constants nor a row of its"
                    + " method name");
        }
    }

    /**
     * The fields the list of read offset sites names for a method ({@link UnsafeOffsetUses#namedFields}), whose code the
     * pin of option {@code unsafe-sun-misc-offsets} checked against the row's digest before the analysis started; null
     * when the method has no such row or a field it names is not in the analysed world.
     */
    private @Nullable List<JField> pinnedFields(final JMethod container) {
        final OffsetUniverse offsets = Objects.requireNonNull(this.universe, "checked by universeStmt");
        return offsets.resolved
                .computeIfAbsent(container, method -> {
                    final List<String> texts = offsets.pinned.get(CallGraphDump.key(method));
                    return Optional.ofNullable(texts == null ? null : this.resolveFields(texts));
                })
                .orElse(null);
    }

    /**
     * The fields of a row's tokens ({@link UnsafeOffsetUses#namedFields}): {@code owner#name} the field the owner
     * declares, {@code *#name} every field of that name a class of the analysed world declares, {@code owner+#*} every
     * field the owner, a subclass of it or a superclass of it declares; null when a named owner, or the field of an
     * {@code owner#name}, is not in the analysed world. A {@code *#name} no class of the world declares adds nothing: a
     * lookup of that name finds no field there, so the site meets none.
     */
    private @Nullable List<JField> resolveFields(final List<String> texts) {
        final ClassHierarchy hierarchy = CallGraphDump.require(this.solver).getHierarchy();
        final Set<JField> resolved = new LinkedHashSet<>();
        for (final String text : texts) {
            final int split = text.indexOf('#');
            final String owner = text.substring(0, split);
            final String name = text.substring(split + 1);
            final @Nullable Collection<JField> tokenFields;
            if (UnsafeOffsetUses.EVERY_FIELD.equals(text)) {
                tokenFields = hierarchy
                        .allClasses()
                        .flatMap(type -> type.getDeclaredFields().stream())
                        .toList();
            } else if ("*".equals(owner)) {
                tokenFields = hierarchy
                        .allClasses()
                        .flatMap(type -> type.getDeclaredFields().stream())
                        .filter(field -> field.getName().equals(name))
                        .toList();
            } else if (owner.endsWith("+")) {
                final JClass root = hierarchy.getClass(owner.substring(0, owner.length() - 1));
                tokenFields = root == null ? null : classTreeFields(hierarchy, root);
            } else {
                final JClass type = hierarchy.getClass(owner);
                final JField field = type == null ? null : unambiguousDeclaredField(type, name);
                tokenFields = field == null ? null : List.of(field);
            }
            if (tokenFields == null) {
                return null;
            }
            resolved.addAll(tokenFields);
        }
        return List.copyOf(resolved);
    }

    /** The fields a class, each of its subclasses and each of its superclasses declare. */
    private static List<JField> classTreeFields(final ClassHierarchy hierarchy, final JClass root) {
        final Set<JClass> types = new LinkedHashSet<>(hierarchy.getAllSubclassesOf(root));
        for (JClass type = root; type != null; type = type.getSuperClass()) {
            types.add(type);
        }
        final List<JField> fields = new ArrayList<>();
        types.forEach(type -> fields.addAll(type.getDeclaredFields()));
        return fields;
    }

    /**
     * Watches the receiver or name of a {@code Field} lookup of {@code Class} in every context for option
     * {@code unsafe-offset-universe} ({@link #universeLookup}); once per variable and lookup (one variable may feed
     * several lookups), with the objects it holds already.
     */
    private void watchLookup(final Var variable, final Invoke invoke) {
        final Accesses accesses = this.accessesOf(variable);
        if (accesses.fieldLookups.contains(invoke)) {
            return;
        }
        accesses.fieldLookups.add(invoke);
        for (final CSVar held :
                CallGraphDump.require(this.solver).getCSManager().getCSVarsOf(variable)) {
            final PointsToSet pts = held.getPointsToSet();
            if (pts != null) {
                this.universeLookup(held.getContext(), invoke, pts);
            }
        }
    }

    /**
     * Gives the result of a {@code Field} lookup of {@code Class} in a context a {@code Field} of a class the analysis
     * cannot name ({@link #addUnknownField}) once its receiver holds a {@code Class} object that names no class (the
     * reflection model's unknown class) or its name a string that is no constant: the reflection model's lookup then
     * gives no object, while the run gives a field the analysis does not know.
     */
    private void universeLookup(final Context context, final Invoke invoke, final PointsToSet pts) {
        for (final CSObj object : pts) {
            final String type = object.getObject().getType().getName();
            if ((type.equals(CLASS) && CSObjs.toTypeOrArray(object) == null)
                    || (type.equals(String.class.getName()) && CSObjs.toString(object) == null)) {
                this.addUnknownField(context, invoke);
                return;
            }
        }
    }

    /**
     * Makes the result of a {@code Field} lookup in a context hold a {@code Field} of a class the analysis cannot name,
     * one mock object per lookup (in a mock array per lookup for the array lookups): at an open static field base it
     * stands for every class. It names no field of the universe, which comes from the bytecode only
     * ({@link #universeOffsetCall}).
     */
    private void addUnknownField(final Context context, final Invoke invoke) {
        final OffsetUniverse offsets = this.universe;
        final Var result = invoke.getResult();
        if (offsets == null || result == null || !offsets.marked.add(new LookupInContext(invoke, context))) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context empty = current.getContextSelector().getEmptyContext();
        final ClassType fieldType = current.getTypeSystem().getClassType(REFLECT_FIELD);
        final CSObj field = manager.getCSObj(
                empty, current.getHeapModel().getMockObj(UNKNOWN_FIELD, invoke, fieldType, invoke.getContainer()));
        if (result.getType() instanceof ArrayType) {
            final CSObj array = manager.getCSObj(
                    empty,
                    current.getHeapModel()
                            .getMockObj(
                                    UNKNOWN_FIELDS,
                                    invoke,
                                    current.getTypeSystem().getArrayType(fieldType, 1),
                                    invoke.getContainer()));
            current.addPointsTo(manager.getArrayIndex(array), field);
            current.addPointsTo(manager.getCSVar(context, result), array);
        } else {
            current.addPointsTo(manager.getCSVar(context, result), field);
        }
    }

    /**
     * Adds a field to the universe: an instance reference field from now on reached by the coarse
     * {@code sun.misc.Unsafe} accesses on every object of a class declaring or inheriting it, those applied before
     * included (the universe summaries are linked to it and the deferred accesses applied, {@link #linkUniverse}). A
     * static or primitive field adds nothing: a static field base keeps the model without the rule, and an access of a
     * reference with a primitive field's offset is undefined.
     */
    private void addToUniverse(final JField field) {
        final OffsetUniverse offsets = this.universe;
        if (offsets == null
                || field.isStatic()
                || !(field.getType() instanceof ReferenceType)
                || !offsets.fields.add(field)) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        offsets.summarised.forEach((type, objects) -> {
            if (this.referenceFields
                    .computeIfAbsent(type, VarHandlePlugin::fields)
                    .contains(field)) {
                for (final CSObj object : objects) {
                    this.linkUniverse(
                            current,
                            manager,
                            offsets,
                            object,
                            this.sunMiscVisible(List.of(manager.getInstanceField(object, field))));
                }
            }
        });
    }

    /**
     * Adds the flows of coarse {@code sun.misc.Unsafe} accesses into and out of the fields of one object (no array, no
     * static field base) that are in the universe, through the object's universe summaries: linked into and from the
     * fields in the universe now, and to each field that joins it later ({@link #addToUniverse}). An object none of
     * whose fields is in the universe gets no summary yet: the accesses are kept ({@link OffsetUniverse#deferred}) and
     * applied when its first field is linked ({@link #linkUniverse}), so its summaries and their flows are the ones they
     * would be had they been made now; an object no field of which is ever linked gets none.
     */
    private void applyUniverse(
            final Solver current,
            final CSManager manager,
            final OffsetUniverse offsets,
            final Context context,
            final CSObj object,
            final JClass type,
            final List<Pointer> contents,
            final List<Coarse> accesses) {
        final List<Pointer> reached = new ArrayList<>();
        for (final Pointer target : this.sunMiscVisible(contents)) {
            if (target instanceof InstanceField instance && offsets.fields.contains(instance.getField())) {
                reached.add(target);
            }
        }
        if (!offsets.stored.contains(object)
                && !offsets.loaded.contains(object)
                && !offsets.deferred.containsKey(object)) {
            offsets.summarised.computeIfAbsent(type, key -> new ArrayList<>()).add(object);
        }
        if (reached.isEmpty()) {
            // The universe only grows, so an object that has a summary reaches a field: this one has none yet.
            defer(offsets, context, object, accesses);
            return;
        }
        for (final Coarse access : accesses) {
            if (!access.elementsOnly()) {
                this.applyUniverseAccess(current, manager, offsets, context, object, reached, access);
            }
        }
    }

    /** Adds the flows of one coarse access through an object's universe summaries, made on first use. */
    private void applyUniverseAccess(
            final Solver current,
            final CSManager manager,
            final OffsetUniverse offsets,
            final Context context,
            final CSObj object,
            final List<Pointer> reached,
            final Coarse access) {
        if (!access.stored().isEmpty()) {
            reached.forEach(this.writes()::stored);
            if (this.typedUniverseSummaries) {
                this.storeTyped(current, manager, offsets, context, object, reached, access.stored());
            } else {
                final Pointer summary = manager.getMockPointer(UNIVERSE_STORED_SUMMARY, object, objectType(current));
                if (offsets.stored.add(object)) {
                    this.linkStored(current, summary, reached);
                }
                for (final Var value : access.stored()) {
                    current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, manager.getCSVar(context, value), summary));
                    this.sites.addCoarseEdge();
                }
            }
        }
        final Var loaded = access.loaded();
        if (loaded != null) {
            final Pointer summary = manager.getMockPointer(UNIVERSE_LOADED_SUMMARY, object, objectType(current));
            if (offsets.loaded.add(object)) {
                this.linkLoaded(current, summary, reached);
            }
            current.addPFGEdge(
                    new PointerFlowEdge(FlowKind.OTHER, summary, manager.getCSVar(context, loaded)), loaded.getType());
            this.sites.addCoarseEdge();
        }
    }

    /**
     * Adds the flows of the stored values of one coarse access through an object's typed universe stored summaries
     * (option {@code unsafe-universe-typed-summaries}): on the object's first store its summaries are made and linked to
     * the reached fields ({@link #linkTyped}); each stored value new to the object flows into every summary of it through
     * the summary's type filter. A field of declared type {@code T} thereby receives the stored objects assignable to
     * {@code T}, as from the one summary per object, which takes every stored object and flows into the field through
     * the same filter; the summary itself holds only those objects.
     */
    private void storeTyped(
            final Solver current,
            final CSManager manager,
            final OffsetUniverse offsets,
            final Context context,
            final CSObj object,
            final List<Pointer> reached,
            final List<Var> stored) {
        final TypedStored typed = offsets.typed.computeIfAbsent(object, key -> new TypedStored());
        if (offsets.stored.add(object)) {
            this.linkTyped(current, manager, object, typed, reached);
        }
        for (final Var value : stored) {
            final Pointer source = manager.getCSVar(context, value);
            if (typed.sources.add(source)) {
                typed.summaries.forEach((type, summary) -> {
                    current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, source, summary), type);
                    this.sites.addCoarseEdge();
                });
            }
        }
    }

    /**
     * Links an object's typed universe stored summaries into more of its fields that take stores: each into the fields
     * of its type; a field of a type the object has no summary of yet gets a new summary, into which every stored value
     * of the object so far flows through that type's filter.
     */
    private void linkTyped(
            final Solver current,
            final CSManager manager,
            final CSObj object,
            final TypedStored typed,
            final List<Pointer> targets) {
        for (final Pointer target : targets) {
            if (!takesStores(target)) {
                continue;
            }
            final Type type = target.getType();
            Pointer summary = typed.summaries.get(type);
            if (summary == null) {
                final Pointer made = manager.getMockPointer(UNIVERSE_STORED_SUMMARY, object, type);
                typed.summaries.put(type, made);
                for (final Pointer source : typed.sources) {
                    current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, source, made), type);
                    this.sites.addCoarseEdge();
                }
                summary = made;
            }
            current.addPFGEdge(new PointerFlowEdge(storeKind(target), summary, target), type);
            this.sites.addCoarseEdge();
        }
    }

    /** Keeps the coarse accesses applied in a context on an object none of whose fields is in the universe yet. */
    private static void defer(
            final OffsetUniverse offsets, final Context context, final CSObj object, final List<Coarse> accesses) {
        final List<Coarse> kept = new ArrayList<>(accesses.size());
        for (final Coarse access : accesses) {
            if (!access.elementsOnly()) {
                kept.add(access);
            }
        }
        // The key marks the object as registered in summarised even when nothing is kept.
        final List<Deferred> waiting = offsets.deferred.computeIfAbsent(object, key -> new ArrayList<>(1));
        if (!kept.isEmpty()) {
            waiting.add(new Deferred(context, List.copyOf(kept)));
        }
    }

    /**
     * Links an object's universe summaries to more of its fields (a store into each, a load from each); the coarse
     * accesses applied on it before any of its fields was in the universe ({@link OffsetUniverse#deferred}) are applied
     * through its summaries now, made and linked to these fields if it has none.
     */
    private void linkUniverse(
            final Solver current,
            final CSManager manager,
            final OffsetUniverse offsets,
            final CSObj object,
            final List<Pointer> targets) {
        if (offsets.stored.contains(object)) {
            targets.forEach(this.writes()::stored);
            if (this.typedUniverseSummaries) {
                this.linkTyped(
                        current, manager, object, Objects.requireNonNull(offsets.typed.get(object), "stored"), targets);
            } else {
                this.linkStored(
                        current, manager.getMockPointer(UNIVERSE_STORED_SUMMARY, object, objectType(current)), targets);
            }
        }
        if (offsets.loaded.contains(object)) {
            this.linkLoaded(
                    current, manager.getMockPointer(UNIVERSE_LOADED_SUMMARY, object, objectType(current)), targets);
        }
        final List<Deferred> waiting = offsets.deferred.get(object);
        if (waiting != null && !waiting.isEmpty() && !targets.isEmpty()) {
            // The object's first linked fields: the accesses applied before take summaries now, linked to them.
            for (final Deferred applied : waiting) {
                for (final Coarse access : applied.accesses()) {
                    this.applyUniverseAccess(current, manager, offsets, applied.context(), object, targets, access);
                }
            }
            waiting.clear();
        }
    }

    /**
     * Makes option {@code unsafe-offset-universe} stand down (once, with one log line): the universe summaries made
     * so far are linked to every field the model without the rule reaches on their objects, and the deferred accesses
     * applied through summaries linked to those fields ({@link #linkUniverse}); the accesses to come take that model.
     */
    private void standDown(final String reason) {
        final OffsetUniverse offsets = this.universe;
        if (offsets == null) {
            return;
        }
        this.universe = null;
        diagnose(UNIVERSE_STANDS_DOWN, reason);
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        for (final List<CSObj> objects : offsets.summarised.values()) {
            for (final CSObj object : objects) {
                this.linkUniverse(
                        current, manager, offsets, object, this.sunMiscVisible(this.contents(object, manager)));
            }
        }
    }

    private void startUniverse() {
        if (this.sunMiscFilter == null) {
            diagnose(
                    UNIVERSE_STANDS_DOWN,
                    "it rests on " + CallGraphRun.UNSAFE_SUN_MISC_OFFSETS_OPTION + ", which is not set");
        } else {
            // A malformed row cannot reach here: CallGraphRun reads every row of the list before the analysis
            // whenever unsafe-sun-misc-offsets is set, which the universe rests on.
            try {
                final List<Path> client =
                        UpcallPlugin.paths(World.get().getOptions().getAppClassPath());
                this.universe = new OffsetUniverse(UnsafeOffsetUses.namedFields(
                        client.getFirst(),
                        UpcallPlugin.paths(World.get().getOptions().getClassPath())));
            } catch (final IOException e) {
                diagnose(UNIVERSE_STANDS_DOWN, "the list " + UnsafeOffsetUses.LIST + " cannot be read: " + e);
            }
        }
    }

    /** The method, line and method reference of a call, for a log line. */
    private static String site(final Invoke invoke) {
        return invoke.getContainer().getSignature() + " line " + invoke.getLineNumber() + " (" + invoke.getMethodRef()
                + ")";
    }

    @Override
    public void onNewStmt(final Stmt stmt, final JMethod container) {
        if (!(stmt instanceof Invoke invoke)) {
            return;
        }
        this.accessibleCall(invoke, container);
        if (this.streamCalls != null) {
            this.streamCalls.reached(invoke);
        }
        if (!(invoke.getInvokeExp() instanceof InvokeInstanceExp call)) {
            return;
        }
        final MethodRef method = call.getMethodRef();
        final String owner = method.getDeclaringClass().getName();
        if (owner.equals(VAR_HANDLE)) {
            final Access access = MODES.get(method.getName());
            if (access != null) {
                this.handleAccess(invoke, call, access, container);
            }
        } else if (owner.equals(UNSAFE) || owner.equals(SUN_UNSAFE)) {
            this.unsafeCall(invoke, call, container);
        } else if (owner.equals(REFERENCE_UPDATER)) {
            this.updaterCall(invoke, call, container);
        } else {
            this.fieldLookupStmt(invoke, call, container);
        }
    }

    private void unsafeCall(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        this.universeStmt(invoke, call, container);
        final MethodRef method = call.getMethodRef();
        if (method.getName().equals(STATIC_FIELD_BASE)) {
            this.staticFieldBase(invoke, call, container);
            return;
        }
        final Access access = unsafeAccess(method);
        if (access != null) {
            this.unsafeAccessSite(invoke, call.getArgs(), access, container);
        }
    }

    /** Registers a {@code Field} lookup of {@code Class} for option {@code unsafe-offset-universe}. */
    private void fieldLookupStmt(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        if (call.getMethodRef().getDeclaringClass().getName().equals(CLASS)
                && FIELD_LOOKUPS.contains(call.getMethodRef().getName())) {
            this.universeStmt(invoke, call, container);
        }
    }

    /**
     * Registers an offset call of {@code Unsafe} or a {@code Field} lookup of {@code Class} for option
     * {@code unsafe-offset-universe}. A statement met before {@link #onStart} (an entry method another plugin adds when
     * it starts) waits for it.
     */
    private void universeStmt(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        if (!this.pluginStarted) {
            this.beforeStart.add(invoke);
            return;
        }
        if (this.universe == null) {
            return;
        }
        if (call.getMethodRef().getDeclaringClass().getName().equals(CLASS)) {
            this.watchLookup(call.getBase(), invoke);
            if (!call.getArgs().isEmpty()) {
                this.watchLookup(call.getArgs().get(0), invoke);
            }
        } else {
            this.universeOffsetCall(invoke, call, container);
        }
    }

    /**
     * Models a reference access of {@code Unsafe} by its offset: a pass-through inside {@code Unsafe} is left to the
     * method's callers, a field offset moves the named fields only, an element offset the elements only, and any other
     * access is coarse and recorded.
     */
    private void unsafeAccessSite(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        if (stored(arguments, access).isEmpty() && loaded(invoke, access) == null) {
            return;
        }
        if (this.compareLoads && stored(arguments, access).isEmpty() && isOnlyCompared(invoke.getResult(), container)) {
            this.comparedLoadSites++;
            return;
        }
        this.traceSteps = 0;
        if (this.deferUpdaterAccess(invoke, arguments, access, container)) {
            return;
        }
        if (this.isPassThrough(invoke, arguments, access, container)) {
            this.addPassThrough(invoke, arguments, access, container);
            return;
        }
        if (this.addSerial(invoke, arguments, access, container)) {
            return;
        }
        this.unsafeOffsetSite(invoke, arguments, access, container);
    }

    /**
     * Models a reference access of {@code Unsafe} that {@link #unsafeAccessSite} keeps by where its object and offset
     * come from: an array typed object or an element offset reach the elements only, a field offset the named fields
     * only; an access in an encapsulated JDK method waits for its call edge, and any other access is coarse and recorded.
     */
    private void unsafeOffsetSite(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        if (this.arrayElements && isReferenceArray(arguments.get(0), container, new HashSet<>())) {
            this.arrayTypedSites++;
            this.addCoarse(invoke, arguments, access, true);
            return;
        }
        final OffsetSources offset = new OffsetSources();
        this.traceOffset(arguments.get(1), container, new HashSet<>(), offset);
        final List<JField> preciseFields = offset.preciseFields();
        if (preciseFields != null) {
            this.preciseSites++;
            final List<Var> stored = stored(arguments, access);
            final Var loaded = loaded(invoke, access);
            this.accessesOf(arguments.get(0))
                    .precise
                    .add(new Precise(preciseFields, stored, loaded, new Coarse(invoke, stored, loaded, false)));
        } else if (offset.hasNoFieldSource()
                && this.elementDerived(arguments.get(1), container, new DerivedTrace()) == Derived.YES) {
            this.elementSites++;
            this.addCoarse(invoke, arguments, access, true);
        } else if (this.defersEncapsulated(container)) {
            this.encapsulatedSites++;
            this.sites.addEncapsulated(invoke);
            this.encapsulated
                    .computeIfAbsent(container, key -> new ArrayList<>())
                    .add(new PassThrough(invoke, arguments, access));
        } else {
            this.addRecordedCoarse(invoke, arguments, access);
        }
    }

    /**
     * Whether a coarse access inside a method waits for a call edge the JVM may take into it: the method is an
     * encapsulated member of the JDK ({@link #isEncapsulatedJdkMethod}), is no entry of the analysis, and no such edge
     * has reached it yet. An entry method is reached without a call edge, so it turns active here.
     */
    private boolean defersEncapsulated(final JMethod container) {
        if (!isEncapsulatedJdkMethod(container) || this.activeEncapsulated.contains(container)) {
            return false;
        }
        if (this.isEntry(container)) {
            this.activeEncapsulated.add(container);
            return false;
        }
        return true;
    }

    /**
     * Whether a method is an encapsulated member of the JDK: its class lies in a {@code java.} package (which only the
     * JDK's own modules may define) and the class or the method is neither public nor protected. Core reflection
     * invokes it only for a caller of the same package, or once {@code setAccessible} succeeded on its {@code Method}
     * or {@code Constructor}, which for a caller outside the declaring module needs the package opened to it; no JDK
     * module opens a {@code java.} package to all modules.
     */
    static boolean isEncapsulatedJdkMethod(final JMethod method) {
        final JClass owner = method.getDeclaringClass();
        // A class initializer has no access flags of its own, yet the JVM runs it, reached without a call edge.
        if (method.isStaticInitializer() || !owner.getName().startsWith(JDK_JAVA_PREFIX)) {
            return false;
        }
        final boolean ownerAccessible = owner.isPublic() || owner.isProtected();
        final boolean methodAccessible = method.isPublic() || method.isProtected();
        return !ownerAccessible || !methodAccessible;
    }

    /**
     * Records a call edge into an encapsulated member of the JDK: an edge the JVM may take (a call in code, a lambda or
     * a callback, or a reflective call from a class of the member's own package) turns the coarse accesses inside it
     * active; a reflective call from elsewhere waits for {@code setAccessible} on the member ({@link #onPhaseFinish}).
     */
    private void encapsulatedEdge(final Edge<CSCallSite, CSMethod> edge, final JMethod callee) {
        if (this.activeEncapsulated.contains(callee)) {
            return;
        }
        if (this.referencesLinkageOnly && this.deadReferencesEdge(edge, callee)) {
            return;
        }
        if (isRefusedReflectiveCall(edge, callee)) {
            // Only a member with waiting accesses: an access found later in another member is a reach without a
            // refused edge, which the phase's end turns active (activatedAtPhaseEnd).
            if (this.encapsulated.containsKey(callee)) {
                this.reflectivelyReached.add(callee);
            }
        } else {
            this.activateEncapsulated(callee);
        }
    }

    /**
     * Option {@code varhandle-references-linkage-only}: whether a call edge into an encapsulated JDK member is one the
     * premise rules out ({@link VarHandleReferencesDoor#isReflectiveInvoke}, from any caller) into an access method of
     * {@code VarHandleReferences}; such an edge is counted and marks the member reflectively reached, unconditionally
     * (also before its accesses are found), so the phase's end does not take the member for one reached without a
     * refused edge, and {@link #addOpened} never counts it opened. Its accesses stay off unless another edge or an entry
     * reaches it.
     */
    private boolean deadReferencesEdge(final Edge<CSCallSite, CSMethod> edge, final JMethod callee) {
        if (!VarHandleReferencesDoor.isAccessMethod(callee) || !VarHandleReferencesDoor.isReflectiveInvoke(edge)) {
            return false;
        }
        this.deadReflectiveEdges++;
        this.reflectivelyReached.add(callee);
        CallGraphDump.require(this.solver)
                .getLeftOut()
                .add(
                        CallGraphRun.VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION,
                        edge.getCallSite().getCallSite(),
                        callee);
        return true;
    }

    /** The {@code VarHandleReferences} access methods whose deferred accesses still wait (for the run's report). */
    private int waitingAccessMethods() {
        int waiting = 0;
        for (final JMethod member : this.encapsulated.keySet()) {
            if (VarHandleReferencesDoor.isAccessMethod(member)) {
                waiting++;
            }
        }
        return waiting;
    }

    /**
     * Option {@code varhandle-references-linkage-only}: whether the run sets it and its pins hold in the analysed world
     * ({@link VarHandleReferencesDoor#standDownReason}), the jars being the analysis's application and class path;
     * logs the stand-down with its reason, or that the option is on. Unset, nothing is read or logged.
     */
    private boolean referencesLinkageOnly(final Solver current, final List<String> rules) {
        if (!rules.contains(CallGraphRun.VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION)) {
            return false;
        }
        final List<String> classPath = new ArrayList<>(World.get().getOptions().getAppClassPath());
        classPath.addAll(World.get().getOptions().getClassPath());
        final Optional<String> reason = VarHandleReferencesDoor.standDownReason(current.getHierarchy(), classPath);
        if (reason.isPresent()) {
            diagnose("{0} stands down: {1}", CallGraphRun.VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION, reason.get());
            return false;
        }
        diagnose(
                "{0} on: pins hold ({1} classes, java.base opens nothing, no class outside java.lang.invoke names"
                        + " VarHandleReferences in {2} class path entries and the JDK image)",
                CallGraphRun.VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION,
                VarHandleReferencesDoor.CLASSES.size(),
                classPath.size());
        return true;
    }

    /**
     * Whether core reflection refuses a call edge of Tai-e's reflection model ({@code ReflectiveCallEdge}; the edges
     * the serialization plugins add at the JDK's own reflective sites are calls the JDK makes after its own
     * {@code setAccessible}) unless the member was made accessible: the site calls {@code Method#invoke},
     * {@code Constructor#newInstance} or {@code Class#newInstance} from another package, and the callee is the member
     * the call names, which holds for a static or private method and a constructor only (an instance method may be
     * reached by dispatch from an accessible method it overrides, whose access the JVM checks instead).
     */
    private static boolean isRefusedReflectiveCall(final Edge<CSCallSite, CSMethod> edge, final JMethod callee) {
        return edge.getClass().getName().equals(TAIE_REFLECTIVE_EDGE)
                && isRefusedByAccess(edge.getCallSite().getCallSite(), callee);
    }

    /**
     * Whether core reflection refuses a reflective call from a site to a callee without {@code setAccessible}
     * ({@link #isRefusedReflectiveCall}, for an edge of Tai-e's reflection model).
     */
    static boolean isRefusedByAccess(final Invoke site, final JMethod callee) {
        return (callee.isStatic() || callee.isPrivate() || callee.isConstructor())
                && isReflectiveCall(site, callee)
                && !packageOf(site.getContainer().getDeclaringClass()).equals(packageOf(callee.getDeclaringClass()));
    }

    /**
     * Whether a call edge from a site to a callee is a reflective call: the site calls {@code Method#invoke},
     * {@code Constructor#newInstance} or {@code Class#newInstance} (final methods of final classes) and the callee is
     * not that method itself but the member the reflection model resolved.
     */
    private static boolean isReflectiveCall(final Invoke site, final JMethod callee) {
        if (site.isDynamic()) {
            return false;
        }
        final MethodRef called = site.getMethodRef();
        final String owner = called.getDeclaringClass().getName();
        final boolean reflective = switch (called.getName()) {
            case "invoke" -> owner.equals(REFLECT_METHOD);
            case "newInstance" -> owner.equals(REFLECT_CONSTRUCTOR) || owner.equals(CLASS);
            default -> false;
        };
        return reflective && !callee.getDeclaringClass().getName().equals(owner);
    }

    private static String packageOf(final JClass type) {
        final String name = type.getName();
        final int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(0, dot);
    }

    /**
     * Turns the coarse accesses deferred inside an encapsulated member of the JDK into recorded coarse accesses (once)
     * and replays the objects each access's object variable already holds in every context.
     */
    private void activateEncapsulated(final JMethod method) {
        if (!this.activeEncapsulated.add(method)) {
            return;
        }
        this.reflectivelyReached.remove(method);
        final List<PassThrough> inside = this.encapsulated.remove(method);
        if (inside == null) {
            return;
        }
        this.activatedEncapsulated++;
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Map<Var, List<Coarse>> byObject = new HashMap<>();
        // A variable with active coarse accesses already counted its objects (onNewPointsToSet): count them once.
        final Set<Var> counted = new HashSet<>();
        for (final PassThrough access : inside) {
            final Accesses existing = this.accessesByBase.get(access.arguments().get(0));
            if (existing != null && !existing.coarse.isEmpty()) {
                counted.add(access.arguments().get(0));
            }
        }
        for (final PassThrough access : inside) {
            final Coarse one = this.addRecordedCoarse(access.site(), access.arguments(), access.access());
            if (one != null) {
                byObject.computeIfAbsent(access.arguments().get(0), key -> new ArrayList<>())
                        .add(one);
            }
        }
        byObject.forEach((object, added) -> this.replay(current, manager, object, added, !counted.contains(object)));
    }

    /**
     * Applies newly active coarse accesses of one object variable to the objects it holds in every context, counting
     * them when asked (when the variable had no active coarse access that counted them already).
     */
    private void replay(
            final Solver current,
            final CSManager manager,
            final Var object,
            final List<Coarse> added,
            final boolean count) {
        for (final CSVar base : manager.getCSVarsOf(object)) {
            final PointsToSet pts = base.getPointsToSet();
            if (pts != null) {
                this.applyCoarse(current, manager, base.getContext(), pts, added);
                if (count) {
                    this.countBase(this.accessesOf(object), pts.size());
                }
            }
        }
    }

    /**
     * Registers a call of {@code setAccessible} or {@code trySetAccessible} in a class of the JDK, the only callers
     * that may open an encapsulated member of the JDK to reflection ({@link #isJdkCaller}); its receiver, or for
     * {@code AccessibleObject.setAccessible(AccessibleObject[], boolean)} its array, is read at each phase's end.
     */
    private void accessibleCall(final Invoke invoke, final JMethod container) {
        if (!isJdkAccessibleCall(invoke, container, this.jdkImage)) {
            return;
        }
        final InvokeExp call = invoke.getInvokeExp();
        if (call instanceof InvokeInstanceExp instance) {
            this.accessibleReceivers.add(instance.getBase());
        } else if (call.getArgCount() == 2) {
            this.accessibleArrays.add(call.getArg(0));
        }
    }

    /**
     * Whether a call in a method is a call of {@code setAccessible} or {@code trySetAccessible} of
     * {@code java.lang.reflect} in a class of the JDK ({@link #isJdkCaller}), whose receiver or array each phase's end
     * reads ({@link #accessibleCall}), with the package-prefix test of {@link #isJdkCallerByPrefix}.
     */
    static boolean isJdkAccessibleCall(final Invoke invoke, final JMethod container) {
        return isJdkAccessibleCall(invoke, container, null);
    }

    /**
     * {@link #isJdkAccessibleCall(Invoke, JMethod)} with the JDK-caller test of option {@code jdk-caller-by-origin}:
     * the image's packages when given, else the package prefixes.
     */
    static boolean isJdkAccessibleCall(
            final Invoke invoke, final JMethod container, final @Nullable JdkImagePackages image) {
        if (invoke.isDynamic()) {
            return false;
        }
        final MethodRef method = invoke.getMethodRef();
        return method.getDeclaringClass().getName().startsWith(REFLECT_PACKAGE_PUBLIC)
                && (method.getName().equals(SET_ACCESSIBLE) || method.getName().equals(TRY_SET_ACCESSIBLE))
                && isJdkCaller(container.getDeclaringClass(), image);
    }

    /**
     * Whether a class belongs to a JDK module: with option {@code jdk-caller-by-origin} ({@link #jdkImage}) exactly
     * when the analysed JDK image holds its package, else by {@link #isJdkCallerByPrefix}.
     */
    private boolean isJdkCaller(final JClass type) {
        return isJdkCaller(type, this.jdkImage);
    }

    private static boolean isJdkCaller(final JClass type, final @Nullable JdkImagePackages image) {
        return image != null ? image.holds(type) : isJdkCallerByPrefix(type);
    }

    /**
     * Whether a class may belong to a JDK module, whose code may open the JDK's encapsulated members to reflection: a
     * class of a named module, or of a package under a prefix of the JDK's modules' packages. Any other class lies in
     * the unnamed module or in a library's module, to which no JDK module opens a {@code java.} package. Counting more
     * classes as the JDK's only activates more accesses.
     */
    private static boolean isJdkCallerByPrefix(final JClass type) {
        if (type.getModuleName() != null) {
            return true;
        }
        final String name = type.getName();
        for (final String prefix : JDK_PACKAGE_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Turns active the encapsulated members the phase's end finds reached, then lets {@link UnifiedSummaries} check
     * itself: after the activations, whose flows are there at once, as the last phase's end is the last time the flows
     * are readable (option {@code release-pointer-flow-graph} drops them before the finish).
     */
    @Override
    public void onPhaseFinish() {
        this.activateAtPhaseEnd();
        if (this.unified != null && this.unified.verifies()) {
            final Solver verified = CallGraphDump.require(this.solver);
            this.unified.verify(
                    verified, this::contents, STORED_SUMMARY, LOADED_SUMMARY, this.arrivals(verified.getCSManager()));
        }
    }

    /**
     * Turns active the waiting encapsulated members of the JDK that a phase's end finds reached by a call the JVM may
     * take ({@link #activatedAtPhaseEnd}). Each phase's end reads every JDK call of {@code setAccessible} again, so a
     * member opened after its edge, or an edge after the opening, is found before the analysis ends. The decision and
     * its parts are tested by hand; {@link #opened}'s traversal of the receivers, lazy member placeholders among them,
     * by a fixture in a JDK package ({@code LazyMembersOpenedGraphTest}); the entries and the arrays' elements by no
     * test, as no fixture reaches them.
     */
    private void activateAtPhaseEnd() {
        if (this.encapsulated.isEmpty()) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final Set<JMethod> entries =
                current.getCallGraph().entryMethods().map(CSMethod::getMethod).collect(Collectors.toSet());
        final Set<JMethod> opened = this.reflectivelyReached.isEmpty() ? Set.of() : this.opened(current.getCSManager());
        for (final JMethod member :
                activatedAtPhaseEnd(this.encapsulated.keySet(), this.reflectivelyReached, entries, opened)) {
            this.activateEncapsulated(member);
        }
    }

    /**
     * The waiting encapsulated members of the JDK that a phase's end turns active: each member reached without a
     * refused reflective call (a phase ends only with every call edge processed, so its accesses were found without
     * a call edge, as by {@code initializeClass} or a late entry), each entry, and each member reached only by refused
     * reflective calls whose {@code Method} or {@code Constructor} object reached a JDK call of {@code setAccessible}
     * ({@code opened}). The result is a new list, so activating its members does not change what it iterates.
     */
    static List<JMethod> activatedAtPhaseEnd(
            final Collection<JMethod> waiting,
            final Set<JMethod> reflectivelyReached,
            final Set<JMethod> entries,
            final Set<JMethod> opened) {
        final List<JMethod> activated = new ArrayList<>();
        for (final JMethod member : waiting) {
            if (!reflectivelyReached.contains(member) || entries.contains(member) || opened.contains(member)) {
                activated.add(member);
            }
        }
        return activated;
    }

    /**
     * The reflectively reached members whose {@code Method} or {@code Constructor} objects reached a JDK call of
     * {@code setAccessible} or {@code trySetAccessible}: its receiver, or an element of its array.
     */
    private Set<JMethod> opened(final CSManager manager) {
        final Set<JMethod> opened = new HashSet<>();
        final Set<Obj> expanded = new HashSet<>();
        for (final Var receiver : this.accessibleReceivers) {
            for (final CSVar variable : manager.getCSVarsOf(receiver)) {
                this.addOpened(variable.getPointsToSet(), opened, expanded);
            }
        }
        for (final Var array : this.accessibleArrays) {
            for (final CSVar variable : manager.getCSVarsOf(array)) {
                this.addOpenedElements(manager, variable.getPointsToSet(), opened, expanded);
            }
        }
        return opened;
    }

    /**
     * Logs each encapsulated member of the JDK whose coarse accesses stayed off to the end (reached only by refused
     * reflective calls), by signature with its count of waiting accesses, so a run shows every member the premise
     * leaves out, as a JVM upcall target would be.
     */
    private void logStillWaiting() {
        if (this.encapsulated.isEmpty()) {
            return;
        }
        this.encapsulated.forEach((member, waiting) -> waiting.forEach(access -> CallGraphDump.require(this.solver)
                .getLeftOut()
                .add(CLOSED_PACKAGES, access.site(), access.site().getMethodRef())));
        final String members = this.encapsulated.entrySet().stream()
                .map(entry ->
                        entry.getKey().getSignature() + " (" + entry.getValue().size() + ")")
                .sorted()
                .collect(Collectors.joining(", "));
        LOG.log(
                System.Logger.Level.INFO,
                "Unsafe reference accesses left off in {0} encapsulated JDK members reached only by refused reflective"
                        + " calls: {1}",
                this.encapsulated.size(),
                members);
    }

    /** Adds the reflectively reached members whose objects are elements of some arrays ({@link #addOpened}). */
    private void addOpenedElements(
            final CSManager manager,
            final @Nullable PointsToSet arrays,
            final Set<JMethod> opened,
            final Set<Obj> expanded) {
        if (arrays == null) {
            return;
        }
        for (final CSObj object : arrays) {
            if (object.getObject().getType() instanceof ArrayType) {
                this.addOpened(manager.getArrayIndex(object).getPointsToSet(), opened, expanded);
            }
        }
    }

    /**
     * Adds the reflectively reached members whose {@code Method} or {@code Constructor} objects are among some, a lazy
     * member placeholder standing for each of its members. A placeholder already in {@code expanded} is skipped: its
     * members were added at its first occurrence in this traversal, and they cannot grow during it.
     */
    private void addOpened(final @Nullable PointsToSet objects, final Set<JMethod> opened, final Set<Obj> expanded) {
        if (objects == null) {
            return;
        }
        for (final CSObj object : objects) {
            final Obj obj = object.getObject();
            if (LazyMembers.isPlaceholder(obj) && !expanded.add(obj)) {
                continue;
            }
            for (final JMethod member : reflectedMembers(obj)) {
                if (this.reflectivelyReached.contains(member)
                        && !(this.referencesLinkageOnly && VarHandleReferencesDoor.isAccessMethod(member))) {
                    opened.add(member);
                }
            }
        }
    }

    /**
     * The methods a {@code Method} or {@code Constructor} object of the reflection model stands for: for a concrete
     * member object the one its allocation names; for a lazy member placeholder of Tai-e (option
     * {@code reflection-members-lazy}) the methods among its members so far, which only grow; none for any other
     * object.
     */
    static List<JMethod> reflectedMembers(final Obj object) {
        if (object.getAllocation() instanceof JMethod member) {
            return List.of(member);
        }
        if (!LazyMembers.isPlaceholder(object)) {
            return List.of();
        }
        final List<JMethod> methods = new ArrayList<>();
        for (final ClassMember member : LazyMembers.members(object)) {
            if (member instanceof JMethod method) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * Leaves a pass-through access to its method's callers, or makes it coarse and recorded when the method is an
     * entry or was reached from an unmodelled site.
     */
    private void addPassThrough(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        this.passThroughSites++;
        // Tai-e's solver reports a method's statements before the call edge that reached it, so this branch only
        // guards a solver that reports them in the other order. An entry method has no caller that models it,
        // whichever order the solver reports its context and its statements in (onNewCSMethod checks the other).
        if (this.isEntry(container)) {
            this.unmodelledCallees.add(container);
        }
        if (this.unmodelledCallees.contains(container)) {
            this.addRecordedCoarse(invoke, arguments, access);
        } else {
            this.passThroughs
                    .computeIfAbsent(container, key -> new ArrayList<>())
                    .add(new PassThrough(invoke, arguments, access));
        }
    }

    /**
     * Registers an access of the serialization field reflector ({@link #isSerialFieldAccess}) at its object, to move
     * only its objects' serializable fields; returns whether the access is one.
     */
    private boolean addSerial(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        if (!this.isSerialFieldAccess(arguments.get(1), container, new HashSet<>())) {
            return false;
        }
        this.serialSites++;
        this.sites.addSerial(invoke);
        final Coarse added = new Coarse(invoke, stored(arguments, access), loaded(invoke, access), false);
        this.accessesOf(arguments.get(0)).serial.add(added);
        if (this.fills != null && this.streamCalls != null && !added.stored().isEmpty()) {
            this.streamCalls.add(invoke);
            this.fills.addSources(StreamFilledObjects.sources(
                    CallGraphDump.require(this.solver).getHierarchy(), arguments.get(0), invoke));
        }
        return true;
    }

    /** Whether a method is an entry method of the analysis (in any context). */
    private boolean isEntry(final JMethod method) {
        return CallGraphDump.require(this.solver)
                .getCallGraph()
                .entryMethods()
                .anyMatch(entry -> entry.getMethod().equals(method));
    }

    /** Registers the coarse model of an {@code Unsafe} access on its whole object and records the site. */
    private @Nullable Coarse addRecordedCoarse(final Invoke invoke, final List<Var> arguments, final Access access) {
        final Coarse added = this.addCoarse(invoke, arguments, access, false);
        if (added != null) {
            this.coarseUnsafeSites++;
            this.sites.addUnresolved(invoke);
        }
        return added;
    }

    /**
     * Turns the pass-through accesses inside a method of {@code Unsafe} into coarse, recorded accesses when a call
     * edge reaches the method from a site this plugin does not model as an access, and replays the objects their
     * object parameter already holds in every context.
     */
    @Override
    public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        final JMethod callee = edge.getCallee().getMethod();
        if (isEncapsulatedJdkMethod(callee)) {
            this.encapsulatedEdge(edge, callee);
        }
        // By name, as the deferral matches the methods: a class the hierarchy lookup missed never skips activation.
        final String owner = callee.getDeclaringClass().getName();
        if (!(isUnsafeClassName(owner) || owner.equals(REFERENCE_UPDATER_IMPL))
                || isModelledAccess(edge.getCallSite().getCallSite())
                || this.namedUpdaterCalls.contains(edge.getCallSite().getCallSite())) {
            return;
        }
        if (isInternalStaticFieldBase(callee)) {
            this.internalStaticFieldBase(edge, callee);
            return;
        }
        if (this.unmodelledAtSite && this.modelAtSite(edge, callee)) {
            return;
        }
        this.activate(callee, edge);
    }

    /**
     * Models an unmodelled call edge into a pass-through method at its call site in the edge's caller context (option
     * {@code unsafe-unmodelled-at-site}); false, leaving the method to {@link #activate}, when the method has no
     * deferred pass-through access (it has none, or is active already) or the edge is neither a reflective call edge
     * from {@code Method#invoke} with an arguments array nor a plain call of the method's own subsignature.
     */
    private boolean modelAtSite(final Edge<CSCallSite, CSMethod> edge, final JMethod callee) {
        final List<PassThrough> inside = this.passThroughs.get(callee);
        if (inside == null || inside.isEmpty()) {
            return false;
        }
        final Access own = isUnsafeClassName(callee.getDeclaringClass().getName())
                ? unsafeAccess(callee.getRef())
                : updaterAccess(callee.getRef());
        if (own == null) {
            return false;
        }
        final Invoke site = edge.getCallSite().getCallSite();
        final Var arguments =
                edge.getClass().getName().equals(TAIE_REFLECTIVE_EDGE) ? reflectiveArguments(site, callee) : null;
        if (arguments == null && !isPlainCall(edge, site, callee)) {
            return false;
        }
        final SiteModel model = this.siteModels.computeIfAbsent(
                new SiteCallee(site, callee), key -> this.newSiteModel(edge, callee, own, inside));
        final Context context = edge.getCallSite().getContext();
        if (model.fed().add(context)) {
            this.feedSite(model, context, arguments);
        }
        return true;
    }

    /**
     * Feeds a site model in a newly reached caller context: from the arrays its arguments variable holds there, now
     * and later, for a reflective edge (non-null {@code arguments}); from the site's own arguments for a plain one.
     */
    private void feedSite(final SiteModel model, final Context context, final @Nullable Var arguments) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        if (arguments != null) {
            final CSVar csArguments = manager.getCSVar(context, arguments);
            this.siteArguments
                    .computeIfAbsent(csArguments, key -> new ArrayList<>())
                    .add(model);
            this.feedArrays(current, manager, model, context, current.getPointsToSetOf(csArguments));
        } else {
            final List<Var> passed = model.site().getInvokeExp().getArgs();
            feed(current, manager, context, passed.getFirst(), model.object());
            final Var value = model.value();
            if (value != null) {
                feed(current, manager, context, passed.getLast(), value);
            }
        }
    }

    /**
     * Whether an edge is a plain call of a method: not dynamic, not of kind other (a plugin's edge), and its method
     * reference has the callee's subsignature, so the site's arguments are the callee's parameters in order.
     */
    private static boolean isPlainCall(final Edge<CSCallSite, CSMethod> edge, final Invoke site, final JMethod callee) {
        return !site.isDynamic()
                && edge.getKind() != CallKind.OTHER
                && site.getMethodRef().getSubsignature().equals(callee.getSubsignature())
                && site.getInvokeExp().getArgCount() == callee.getParamCount();
    }

    /**
     * Creates the site model of an unmodelled edge into a pass-through method: the variables of its object and stored
     * value, and the coarse access of the method's own kind on them, loading into the site's result; an updater method
     * whose every inside access reaches only volatile fields ({@link #isUpdaterFieldAccess}) keeps that narrowing. The
     * access is registered under the first inside access's site, so its kind ({@code sun.misc} or not) and its record
     * are those an activation gives.
     */
    private SiteModel newSiteModel(
            final Edge<CSCallSite, CSMethod> edge,
            final JMethod callee,
            final Access own,
            final List<PassThrough> inside) {
        final Invoke site = edge.getCallSite().getCallSite();
        // The place, not a counter: these models are made in the order in which the edges come.
        final String place = "-" + CallGraphDump.key(callee) + "-" + site.getIndex();
        final Var objectParameter = callee.getIR().getParam(0);
        final Var valueParameter = callee.getIR().getParam(callee.getParamCount() - 1);
        final Var object = new Var(site.getContainer(), "%unsafeSiteObject" + place, objectParameter.getType(), -1);
        final Var value = own.stores && valueParameter.getType() instanceof ReferenceType
                ? new Var(site.getContainer(), "%unsafeSiteValue" + place, valueParameter.getType(), -1)
                : null;
        final Var loaded = loaded(site, own);
        if (value != null || loaded != null) {
            final Invoke recorded = inside.getFirst().site();
            final Coarse access = new Coarse(recorded, value == null ? List.of() : List.of(value), loaded, false);
            final boolean narrowed =
                    inside.stream().allMatch(passThrough -> this.isUpdaterFieldAccess(passThrough.arguments(), callee));
            final Accesses accesses = this.accessesOf(object);
            (narrowed ? accesses.updater : accesses.coarse).add(access);
            this.sites.addUnresolved(recorded);
        }
        diagnose(
                "pass-through method {0} modelled at its call site by {1} from {2} line {3,number,#}",
                callee.getSignature(),
                edge.getClass().getName(),
                site.getContainer().getSignature(),
                site.getLineNumber());
        return new SiteModel(site, callee, object, value, new HashSet<>());
    }

    /**
     * Feeds a site model in a context from the arrays its arguments variable newly holds there: each array's elements
     * flow into the model's object and stored value, filtered by their types as Tai-e's relay filters them into the
     * callee's parameters; under {@code reflection-args-arity} only an array of unknown length or of the callee's
     * parameter count.
     */
    private void feedArrays(
            final Solver current,
            final CSManager manager,
            final SiteModel model,
            final Context context,
            final PointsToSet arrays) {
        for (final CSObj array : arrays) {
            if (!(array.getObject().getType() instanceof ArrayType)) {
                continue;
            }
            if (this.argumentsArity) {
                final int length = constantLength(array.getObject());
                if (length != UNKNOWN_LENGTH && length != model.callee().getParamCount()) {
                    continue;
                }
            }
            final ArrayIndex elements = manager.getArrayIndex(array);
            feed(current, manager, context, elements, model.object());
            final Var value = model.value();
            if (value != null) {
                feed(current, manager, context, elements, value);
            }
        }
    }

    /** Adds the flow of a site's argument variable into a variable of a site model, filtered by the latter's type. */
    private static void feed(
            final Solver current,
            final CSManager manager,
            final Context context,
            final Var argument,
            final Var target) {
        feed(current, manager, context, manager.getCSVar(context, argument), target);
    }

    /** Adds the flow of a pointer into a variable of a site model in a context, filtered by the variable's type. */
    private static void feed(
            final Solver current,
            final CSManager manager,
            final Context context,
            final Pointer source,
            final Var target) {
        current.addPFGEdge(
                new PointerFlowEdge(FlowKind.PARAMETER_PASSING, source, manager.getCSVar(context, target)),
                target.getType());
    }

    /**
     * The constant length of an array object, from its allocation {@code new T[c]} with a constant {@code c}, as
     * Tai-e's {@code ArityRelays} reads it; {@link #UNKNOWN_LENGTH} for any other array.
     */
    private static int constantLength(final Obj array) {
        if (array.getAllocation() instanceof New allocation
                && allocation.getRValue() instanceof NewArray newArray
                && newArray.getLength().isConst()
                && newArray.getLength().getConstValue() instanceof IntLiteral literal
                && literal.getValue() >= 0) {
            return literal.getValue();
        }
        return UNKNOWN_LENGTH;
    }

    /**
     * Gives the variable the call site of an unmodelled call edge into
     * {@code jdk.internal.misc.Unsafe#staticFieldBase(Field)} returns into a static field base of its own (one per call
     * site), in the edge's caller context: its classes are those of the {@code Field} objects the method's parameter
     * holds in any context ({@link FieldOwners}), into which Tai-e passes the edge's argument. A call site that returns
     * into no variable gives the base to no one.
     */
    private void internalStaticFieldBase(final Edge<CSCallSite, CSMethod> edge, final JMethod callee) {
        final Invoke invoke = edge.getCallSite().getCallSite();
        final Var result = invoke.getResult();
        if (result == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        StaticBase site = this.edgeStaticBases.get(invoke);
        if (site == null) {
            final Obj base =
                    current.getHeapModel().getMockObj(STATIC_BASE, invoke, objectType(current), invoke.getContainer());
            site = new StaticBase(invoke, result, base, null, new FieldOwners());
            this.bases.put(base, site);
            this.edgeStaticBases.put(invoke, site);
            this.watchFieldObjects(site, callee.getIR().getParam(0));
        }
        current.addVarPointsTo(edge.getCallSite().getContext(), site.result(), site.base());
    }

    /**
     * Whether a method is {@code jdk.internal.misc.Unsafe#staticFieldBase(Field)}, whose base comes from a native
     * method: only a modelled call of it returns one.
     */
    private static boolean isInternalStaticFieldBase(final JMethod method) {
        return method.getName().equals(STATIC_FIELD_BASE)
                && method.getParamCount() == 1
                && method.getDeclaringClass().getName().equals(UNSAFE);
    }

    /** Refuses the run when {@code jdk.internal.misc.Unsafe#staticFieldBase(Field)} is an entry method. */
    private void refuseInternalStaticFieldBaseEntry(final JMethod method) {
        if (isInternalStaticFieldBase(method) && this.isEntry(method)) {
            throw refusedInternalStaticFieldBase(method, "as an entry");
        }
    }

    /**
     * The refusal of {@code jdk.internal.misc.Unsafe#staticFieldBase(Field)} as an entry: its result, a native
     * method's, would hold no base, so the static fields an access through it moves would be lost silently.
     */
    private static IllegalStateException refusedInternalStaticFieldBase(final JMethod callee, final String how) {
        return new IllegalStateException("refused: a call the analysis does not model reaches "
                + callee.getSignature() + ", whose static field base (a native method's result) no model returns, "
                + how);
    }

    /**
     * Turns the pass-through accesses inside a method of {@code Unsafe} or of the JDK's updater into coarse, recorded
     * accesses (once), and replays the objects their object parameter already holds in every context. The edge is the
     * unmodelled call edge that reached the method, or null for an entry method.
     */
    private void activate(final JMethod callee, final @Nullable Edge<CSCallSite, CSMethod> edge) {
        if (!this.unmodelledCallees.add(callee)) {
            return;
        }
        this.activateStaticBase(callee);
        final List<PassThrough> inside = this.passThroughs.remove(callee);
        if (inside == null) {
            return;
        }
        this.activatedPassThroughs++;
        if (edge != null && edge.getClass().getName().equals(TAIE_REFLECTIVE_EDGE)) {
            this.reflectivelyActivatedPassThroughs++;
        } else {
            this.otherwiseActivatedPassThroughs++;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final List<Coarse> added = new ArrayList<>();
        final List<Coarse> narrowed = new ArrayList<>();
        for (final PassThrough access : inside) {
            this.registerActivated(access, callee, added, narrowed);
        }
        long replayed = 0;
        if (!added.isEmpty() || !narrowed.isEmpty()) {
            // Every pass-through's object is the method's object parameter, so its objects are replayed and counted
            // once.
            replayed =
                    this.replayActivated(current, inside.getFirst().arguments().get(0), added, narrowed);
        }
        logActivation(manager, callee, edge, replayed);
    }

    /**
     * Registers an activated pass-through access: an updater access of option {@code unsafe-updater-fields} on the
     * volatile fields ({@link #addUpdaterFields}, into {@code narrowed}), any other as a coarse, recorded access (into
     * {@code added}).
     */
    private void registerActivated(
            final PassThrough access, final JMethod callee, final List<Coarse> added, final List<Coarse> narrowed) {
        if (this.isUpdaterFieldAccess(access.arguments(), callee)) {
            final Coarse one = this.addUpdaterFields(access.site(), access.arguments(), access.access());
            if (one != null) {
                narrowed.add(one);
            }
            return;
        }
        final Coarse one = this.addRecordedCoarse(access.site(), access.arguments(), access.access());
        if (one != null) {
            added.add(one);
        }
    }

    /**
     * Applies newly registered coarse and updater accesses of a variable to the objects it already holds in every
     * context; returns the number of objects replayed.
     */
    private long replayActivated(
            final Solver current, final Var object, final List<Coarse> added, final List<Coarse> narrowed) {
        final CSManager manager = current.getCSManager();
        long replayed = 0;
        for (final CSVar base : manager.getCSVarsOf(object)) {
            final PointsToSet pts = base.getPointsToSet();
            if (pts == null) {
                continue;
            }
            if (!added.isEmpty()) {
                this.applyCoarse(current, manager, base.getContext(), pts, added);
                this.countBase(this.accessesOf(object), pts.size());
            }
            if (!narrowed.isEmpty()) {
                this.applyUpdater(current, manager, base.getContext(), pts, narrowed);
            }
            replayed += pts.size();
        }
        return replayed;
    }

    /**
     * Sends the pass-through diagnostics to a sink instead of the logger and returns the sink they went to before (a
     * seam for the tests, since Tai-e creates the plugin by its class name).
     */
    static Consumer<String> divertDiagnostics(final Consumer<String> sink) {
        final Consumer<String> previous = diagnostics;
        diagnostics = Objects.requireNonNull(sink);
        return previous;
    }

    /** Formats one diagnostic line ({@link MessageFormat}) and sends it to the diagnostics sink. */
    private static void diagnose(final String pattern, final Object... arguments) {
        diagnostics.accept(MessageFormat.format(pattern, arguments));
    }

    /** The default diagnostics sink: the plugin's logger at INFO. */
    private static void logInfo(final String line) {
        LOG.log(System.Logger.Level.INFO, line);
    }

    /**
     * Logs an activation of a method's pass-through accesses: the edge's class, its caller and line, the arrays its
     * reflective arguments array variable holds and their elements (Tai-e's args relay into every parameter), and the
     * objects replayed. Reads existing pointers only (never creates one), so the log changes no result.
     */
    private static void logActivation(
            final CSManager manager,
            final JMethod callee,
            final @Nullable Edge<CSCallSite, CSMethod> edge,
            final long replayed) {
        if (edge == null) {
            diagnose(
                    "pass-through method {0} activated as an entry (no call edge), {1,number,#} objects replayed",
                    callee.getSignature(), replayed);
            return;
        }
        final Invoke site = edge.getCallSite().getCallSite();
        final Var args = reflectiveArguments(site, callee);
        final String relay;
        if (args == null) {
            relay = "none";
        } else {
            final Set<CSObj> arrays = new HashSet<>();
            for (final CSVar csArgs : manager.getCSVarsOf(args)) {
                final PointsToSet pts = csArgs.getPointsToSet();
                if (pts != null && csArgs.getContext().equals(edge.getCallSite().getContext())) {
                    pts.forEach(arrays::add);
                }
            }
            long elements = 0;
            if (!arrays.isEmpty()) {
                for (final ArrayIndex index : manager.getArrayIndexes()) {
                    final PointsToSet pts = index.getPointsToSet();
                    if (pts != null && arrays.contains(index.getArray())) {
                        elements += pts.size();
                    }
                }
            }
            relay = arrays.size() + " arrays of " + elements + " element objects";
        }
        diagnose(
                "pass-through method {0} activated by {1} from {2} line {3,number,#}, args relay {4}, {5,number,#}"
                        + " objects replayed",
                callee.getSignature(),
                edge.getClass().getName(),
                site.getContainer().getSignature(),
                site.getLineNumber(),
                relay,
                replayed);
    }

    /** The arguments array variable of a reflective call site (its last argument when an array), or null. */
    private static @Nullable Var reflectiveArguments(final Invoke site, final JMethod callee) {
        if (!isReflectiveCall(site, callee)) {
            return null;
        }
        final List<Var> arguments = site.getInvokeExp().getArgs();
        if (arguments.isEmpty()) {
            return null;
        }
        final Var last = arguments.getLast();
        return last.getType() instanceof ArrayType ? last : null;
    }

    /**
     * Gives the call inside {@code sun.misc.Unsafe#staticFieldBase}, deferred to the method's callers, its own base
     * when the method is reached without a modelled call: in every context the method has, and (through
     * {@link #onNewCSMethod}) every context it gets. Its argument is the method's parameter, so the base stands for
     * the classes of the {@code Field} objects that parameter holds ({@link FieldOwners}).
     */
    private void activateStaticBase(final JMethod callee) {
        final List<Invoke> deferred = this.deferredStaticBases.remove(callee);
        if (deferred == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        for (final Invoke invoke : deferred) {
            if (!(invoke.getInvokeExp() instanceof InvokeInstanceExp call)) {
                continue;
            }
            final StaticBase site = this.addStaticBase(invoke, call, callee);
            current.getCallGraph()
                    .reachableMethods()
                    .filter(reached -> reached.getMethod().equals(callee))
                    .forEach(reached -> current.addVarPointsTo(reached.getContext(), site.result(), site.base()));
        }
    }

    /**
     * Whether a call site is a reference access of {@code Unsafe} or a call of its {@code staticFieldBase}, which
     * {@link #onNewStmt} models where it is (a call of {@code staticFieldBase} without a result returns its base to no
     * one).
     */
    private static boolean isModelledAccess(final Invoke site) {
        if (!(site.getInvokeExp() instanceof InvokeInstanceExp call)) {
            return false;
        }
        final MethodRef method = call.getMethodRef();
        return isUnsafeClassName(method.getDeclaringClass().getName())
                && (unsafeAccess(method) != null
                        || (method.getName().equals(STATIC_FIELD_BASE)
                                && call.getArgs().size() == 1));
    }

    private static boolean isUnsafeClassName(final String name) {
        return name.equals(UNSAFE) || name.equals(SUN_UNSAFE);
    }

    /**
     * Whether an {@code Unsafe} access inside a method only passes the method's access on: the method is an instance
     * reference access of {@code Unsafe} itself, the access's object and offset are the method's object and offset
     * parameters, which the method never reassigns, it stores only the method's stored value (and only when the method
     * stores), and it loads only when the method loads, into a variable the method only returns, compares, or hands to
     * another {@code Unsafe} access as neither its object nor a stored value.
     */
    private boolean isPassThrough(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        if (container.isStatic()
                || !isUnsafeClassName(container.getDeclaringClass().getName())) {
            return false;
        }
        final Access own = unsafeAccess(container.getRef());
        if (own == null) {
            return false;
        }
        final IR ir = container.getIR();
        final MethodIndex index = this.index(container);
        final Var value = ir.getParam(container.getParamCount() - 1);
        return passesParametersOn(arguments, ir, index, value)
                && movesAsItsMethod(invoke, arguments, access, own, value, index);
    }

    /**
     * Whether an access's object and offset are its method's object and offset parameters, and the method never
     * reassigns them or its stored value parameter.
     */
    private static boolean passesParametersOn(
            final List<Var> arguments, final IR ir, final MethodIndex index, final Var value) {
        final Var object = ir.getParam(0);
        final Var offset = ir.getParam(1);
        return arguments.get(0).equals(object)
                && arguments.get(1).equals(offset)
                && index.definitions(object).isEmpty()
                && index.definitions(offset).isEmpty()
                && index.definitions(value).isEmpty();
    }

    /**
     * Whether an access stores only its method's stored value (when the method stores) and loads only when the method
     * loads, into a variable the method only returns, compares, or hands on as a value that is not stored.
     */
    private static boolean movesAsItsMethod(
            final Invoke invoke,
            final List<Var> arguments,
            final Access access,
            final Access own,
            final Var value,
            final MethodIndex index) {
        for (final Var stored : stored(arguments, access)) {
            if (!own.stores || !stored.equals(value)) {
                return false;
            }
        }
        final Var loaded = loaded(invoke, access);
        return loaded == null || (own.loads && isOnlyReturnedOrCompared(loaded, index));
    }

    /**
     * Whether every use of a variable is a return, a comparison, or an argument of an {@code Unsafe} reference access
     * that is neither the access's object nor a value it stores.
     */
    private static boolean isOnlyReturnedOrCompared(final Var variable, final MethodIndex index) {
        for (final Stmt stmt : index.uses(variable)) {
            if (!(stmt instanceof Return) && !(stmt instanceof If) && !isUnstoredAccessValue(stmt, variable)) {
                return false;
            }
        }
        return true;
    }

    /** Whether a statement is an {@code Unsafe} reference access that takes a variable as a value it does not store. */
    private static boolean isUnstoredAccessValue(final Stmt stmt, final Var variable) {
        if (!(stmt instanceof Invoke use
                && use.getInvokeExp() instanceof InvokeInstanceExp call
                && !variable.equals(call.getBase())
                && isModelledAccess(use))) {
            return false;
        }
        final Access access = unsafeAccess(call.getMethodRef());
        return access != null
                && !variable.equals(call.getArgs().get(0))
                && !stored(call.getArgs(), access).contains(variable);
    }

    /**
     * Models a reference access of an {@code AtomicReferenceFieldUpdater} whose receiver is named at its caller, as a
     * field offset access of the updater's field; a call on an unnamed updater is left to the call graph, whose edge
     * into the JDK's updater turns the accesses inside it coarse.
     */
    private void updaterCall(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        final Access access = updaterAccess(call.getMethodRef());
        if (access == null) {
            return;
        }
        final JField field = this.namedUpdater(call.getBase(), container, new HashSet<>());
        if (field == null) {
            this.unnamedUpdaterSites++;
            return;
        }
        this.namedUpdaterSites++;
        this.namedUpdaterCalls.add(invoke);
        final List<Var> arguments = call.getArgs();
        final List<Var> stored = stored(arguments, access);
        final Var loaded = loaded(invoke, access);
        if (stored.isEmpty() && loaded == null) {
            return;
        }
        this.accessesOf(arguments.get(0))
                .precise
                .add(new Precise(List.of(field), stored, loaded, new Coarse(invoke, stored, loaded, false)));
    }

    /**
     * The access of an {@code AtomicReferenceFieldUpdater} reference method taking the object before its values, all
     * declared {@code Object}, by its name; null for any other method.
     */
    private static @Nullable Access updaterAccess(final MethodRef method) {
        final Access access = UPDATER_ACCESSES.get(method.getName());
        final List<Type> parameters = method.getParameterTypes();
        if (access == null || parameters.size() != 1 + access.values) {
            return null;
        }
        for (final Type parameter : parameters) {
            if (!parameter.getName().equals(Object.class.getName())) {
                return null;
            }
        }
        return access;
    }

    /**
     * The field the updater a variable of a method holds updates: every definition must be, through copies and casts,
     * a named static final field ({@link #updaterField}) or a named {@code newUpdater} call ({@link #newUpdaterField}),
     * and all must name the same field; null otherwise, as for a parameter. A variable seen again on the way (a cycle of
     * copies) adds nothing.
     */
    private @Nullable JField namedUpdater(final Var variable, final JMethod method, final Set<Var> visiting) {
        final Set<JField> found = new HashSet<>();
        return this.updaterSources(variable, method, visiting, found) && found.size() == 1
                ? found.iterator().next()
                : null;
    }

    /** Adds the fields of the updaters a variable holds; false when a definition does not name one. */
    private boolean updaterSources(
            final Var variable, final JMethod method, final Set<Var> visiting, final Set<JField> into) {
        // A parameter's value on entry is no definition the trace sees, even when the method also assigns it.
        if (isParameter(variable, method)) {
            return false;
        }
        if (!visiting.add(variable)) {
            return true;
        }
        boolean defined = false;
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                defined = true;
                final boolean named = switch (definition) {
                    case Copy copy -> this.updaterSources(copy.getRValue(), method, visiting, into);
                    case Cast cast -> this.updaterSources(cast.getRValue().getValue(), method, visiting, into);
                    case LoadField load when load.isStatic() -> addNamed(this.updaterField(load), into);
                    case Invoke factory -> addNamed(newUpdaterField(factory), into);
                    default -> false;
                };
                if (!named) {
                    return false;
                }
            }
        }
        return defined;
    }

    /** Adds a named field; false when the field is not named. */
    private static boolean addNamed(final @Nullable JField field, final Set<JField> into) {
        if (field == null) {
            return false;
        }
        into.add(field);
        return true;
    }

    /**
     * The field the updater in a static final field updates: only its own class may store into it, so every store there
     * must name the same field. A field that is not final, has no store, or is met again while it is traced is unnamed.
     */
    private @Nullable JField updaterField(final LoadField load) {
        final JField field = load.getFieldRef().resolveNullable();
        if (field == null || !field.isFinal()) {
            return null;
        }
        final NamedUpdater known = this.updaterFields.get(field);
        if (known != null) {
            return known.field();
        }
        this.updaterFields.put(field, UNNAMED_UPDATER);
        final JField result = this.storedUpdaterField(field);
        this.updaterFields.put(field, new NamedUpdater(result));
        return result;
    }

    /**
     * The field every store into a static field in its own class names through an updater; null when there is no store,
     * a store does not name one, or the stores name more than one.
     */
    private @Nullable JField storedUpdaterField(final JField field) {
        final Set<JField> named = new HashSet<>();
        boolean stored = false;
        boolean all = true;
        for (final JMethod method : field.getDeclaringClass().getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof StoreField store && storesInto(store, field)) {
                    stored = true;
                    all &= this.updaterSources(store.getRValue(), method, new HashSet<>(), named);
                }
            }
        }
        return stored && all && named.size() == 1 ? named.iterator().next() : null;
    }

    /**
     * The field {@code AtomicReferenceFieldUpdater#newUpdater(Class, Class, String)} with a constant class and name
     * makes its updater for: the non-static reference field of that name among the class's own fields, as the JDK's
     * implementation finds it with {@code getDeclaredField}; null for any other call, or no such single field.
     */
    private static @Nullable JField newUpdaterField(final Invoke invoke) {
        if (!(invoke.getInvokeExp() instanceof InvokeStatic call) || !isNewUpdater(call)) {
            return null;
        }
        final JClass holder = classConstant(call.getArgs().get(0)) instanceof ClassType type ? type.getJClass() : null;
        final String name = stringConstant(call.getArgs().get(2));
        final JField field = holder == null || name == null ? null : unambiguousDeclaredField(holder, name);
        return field != null && !field.isStatic() && field.getType() instanceof ReferenceType ? field : null;
    }

    /** Whether a static call is {@code AtomicReferenceFieldUpdater#newUpdater(Class, Class, String)}. */
    private static boolean isNewUpdater(final InvokeStatic call) {
        return call.getMethodRef().getDeclaringClass().getName().equals(REFERENCE_UPDATER)
                && call.getMethodRef().getName().equals(NEW_UPDATER)
                && call.getArgs().size() == 3;
    }

    /**
     * Leaves an {@code Unsafe} access inside the JDK's updater implementation to the method's callers when it only
     * passes the updater's access on ({@link #isUpdaterPassThrough}); true when it did.
     */
    private boolean deferUpdaterAccess(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        if (!this.isUpdaterPassThrough(invoke, arguments, access, container)) {
            return false;
        }
        this.updaterPassThroughSites++;
        // As for a pass-through: an entry method has no caller that models it (onNewCSMethod checks the other order).
        if (this.isEntry(container)) {
            this.unmodelledCallees.add(container);
        }
        if (!this.unmodelledCallees.contains(container)) {
            this.passThroughs
                    .computeIfAbsent(container, key -> new ArrayList<>())
                    .add(new PassThrough(invoke, arguments, access));
        } else if (this.isUpdaterFieldAccess(arguments, container)) {
            this.addUpdaterFields(invoke, arguments, access);
        } else {
            this.addRecordedCoarse(invoke, arguments, access);
        }
        return true;
    }

    /**
     * Whether an updater pass-through access ({@link #isUpdaterPassThrough}) reaches only the volatile reference fields
     * of its objects (option {@code unsafe-updater-fields}): every definition of its offset loads one of the updater's
     * offset fields ({@link UpdaterOffsetFields}). False when the option is off or stands down.
     */
    private boolean isUpdaterFieldAccess(final List<Var> arguments, final JMethod container) {
        final Set<JField> offsets = this.updaterOffsets;
        if (offsets == null || !container.getDeclaringClass().getName().equals(REFERENCE_UPDATER_IMPL)) {
            return false;
        }
        final List<DefinitionStmt<?, ?>> definitions = this.index(container).definitions(arguments.get(1));
        for (final DefinitionStmt<?, ?> definition : definitions) {
            if (!(definition instanceof LoadField load
                    && offsets.contains(load.getFieldRef().resolveNullable()))) {
                return false;
            }
        }
        return !definitions.isEmpty();
    }

    /**
     * Registers an updater access that reaches only the volatile reference fields of each object of its first argument
     * ({@link #applyUpdater}) and records the site, as its offset stays unnamed at the site; the registered model, or
     * null when it moves no reference.
     */
    private @Nullable Coarse addUpdaterFields(final Invoke invoke, final List<Var> arguments, final Access access) {
        final List<Var> stored = stored(arguments, access);
        final Var loaded = loaded(invoke, access);
        if (stored.isEmpty() && loaded == null) {
            return null;
        }
        final Coarse added = new Coarse(invoke, stored, loaded, false);
        this.accessesOf(arguments.get(0)).updater.add(added);
        this.updaterFieldSites++;
        this.sites.addUnresolved(invoke);
        return added;
    }

    /**
     * Adds the flows of updater accesses of one variable into and out of the volatile reference fields of each new
     * object ({@link #volatileFields}); each flow passes only what its receiver can hold. An array has no such field.
     * A static field base keeps the coarse model, as for a field offset.
     */
    private void applyUpdater(
            final Solver current,
            final CSManager manager,
            final Context context,
            final PointsToSet pts,
            final List<Coarse> accesses) {
        for (final CSObj object : pts) {
            if (this.bases.containsKey(object.getObject())) {
                this.applyCoarseTo(current, manager, context, object, accesses);
                continue;
            }
            if (!(object.getObject().getType() instanceof ClassType type)) {
                continue;
            }
            final List<JField> volatiles =
                    this.volatileFields.computeIfAbsent(type.getJClass(), VarHandlePlugin::volatileReferenceFields);
            for (final JField field : volatiles) {
                final Pointer target = manager.getInstanceField(object, field);
                for (final Coarse access : accesses) {
                    this.connectField(current, manager, context, target, access.stored(), access.loaded());
                }
            }
        }
    }

    /**
     * The non-static volatile reference fields a class and its superclasses declare: the fields an updater's offset
     * may address on an instance of the class ({@link UpdaterOffsetFields}).
     */
    private static List<JField> volatileReferenceFields(final @Nullable JClass type) {
        final List<JField> result = new ArrayList<>();
        for (JClass current = type; current != null; current = current.getSuperClass()) {
            for (final JField field : current.getDeclaredFields()) {
                if (!field.isStatic()
                        && field.getType() instanceof ReferenceType
                        && UpdaterOffsetFields.isVolatile(field)) {
                    result.add(field);
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * Whether an {@code Unsafe} access inside a method only passes the access of the JDK's updater on: the method is an
     * instance reference access of {@code AtomicReferenceFieldUpdaterImpl}, the access's object is the method's object
     * parameter and its offset only a final instance field of the updater, neither reassigned, it stores only the
     * method's stored value (and only when the method stores), and it loads only when the method loads, into a variable
     * the method only returns or compares.
     */
    private boolean isUpdaterPassThrough(
            final Invoke invoke, final List<Var> arguments, final Access access, final JMethod container) {
        if (container.isStatic() || !container.getDeclaringClass().getName().equals(REFERENCE_UPDATER_IMPL)) {
            return false;
        }
        final Access own = updaterAccess(container.getRef());
        if (own == null) {
            return false;
        }
        final IR ir = container.getIR();
        final MethodIndex index = this.index(container);
        final Var object = ir.getParam(0);
        final Var value = ir.getParam(container.getParamCount() - 1);
        if (!arguments.get(0).equals(object)
                || !index.definitions(object).isEmpty()
                || !index.definitions(value).isEmpty()
                || !isOwnFinalField(arguments.get(1), container, ir, index)) {
            return false;
        }
        return movesAsItsMethod(invoke, arguments, access, own, value, index);
    }

    /**
     * Whether every definition of a variable of an instance method (at least one) is a load of a final instance field
     * that the method's class declares, from the method's own receiver.
     */
    private static boolean isOwnFinalField(
            final Var variable, final JMethod method, final IR ir, final MethodIndex index) {
        final List<DefinitionStmt<?, ?>> definitions = index.definitions(variable);
        for (final DefinitionStmt<?, ?> definition : definitions) {
            if (!(definition instanceof LoadField load
                    && !load.isStatic()
                    && load.getFieldAccess() instanceof InstanceFieldAccess access
                    && access.getBase().equals(ir.getThis())
                    && isOwnFinal(load.getFieldRef().resolveNullable(), method))) {
                return false;
            }
        }
        return !definitions.isEmpty();
    }

    /** Whether a field is final and declared by a method's class. */
    private static boolean isOwnFinal(final @Nullable JField field, final JMethod method) {
        return field != null && field.isFinal() && field.getDeclaringClass().equals(method.getDeclaringClass());
    }

    /** Logs the updater calls by kind and releases what only the updater model keeps. */
    private void finishUpdaters() {
        LOG.log(
                System.Logger.Level.INFO,
                "AtomicReferenceFieldUpdater accesses: {0} named calls, {1} unnamed calls, {2} accesses inside the JDK's"
                        + " updater left to its callers",
                this.namedUpdaterSites,
                this.unnamedUpdaterSites,
                this.updaterPassThroughSites);
        this.updaterFields.clear();
        this.namedUpdaterCalls.clear();
    }

    @Override
    public void onNewCSMethod(final CSMethod csMethod) {
        final Solver current = CallGraphDump.require(this.solver);
        this.watchParameter(csMethod.getMethod());
        if (this.deserializable != null) {
            this.deserializable.reached(csMethod.getMethod());
        }
        this.refuseInternalStaticFieldBaseEntry(csMethod.getMethod());
        // An entry method is reached by no call site, so no caller models its pass-through accesses: those deferred
        // before the method was known as an entry turn coarse here (unsafeAccessSite checks the other order).
        if ((this.passThroughs.containsKey(csMethod.getMethod())
                        || this.deferredStaticBases.containsKey(csMethod.getMethod()))
                && this.isEntry(csMethod.getMethod())) {
            this.activate(csMethod.getMethod(), null);
        }
        if (this.encapsulated.containsKey(csMethod.getMethod()) && this.isEntry(csMethod.getMethod())) {
            this.activateEncapsulated(csMethod.getMethod());
        }
        final List<Stmt> statements = this.generated.get(csMethod.getMethod());
        if (statements != null) {
            current.addStmts(csMethod, statements);
        }
        final List<StaticBase> calls = this.staticBases.get(csMethod.getMethod());
        if (calls != null) {
            for (final StaticBase call : calls) {
                current.addVarPointsTo(csMethod.getContext(), call.result(), call.base());
            }
        }
    }

    /**
     * Registers the mock object a reached call of {@code Unsafe#staticFieldBase(Field)} returns, with the classes its
     * argument names. The call inside {@code sun.misc.Unsafe#staticFieldBase} only passes its parameter on: the call
     * of that method has the base. A base of an unnamed class inside a reflection field accessor stands for no class
     * (the reflection model moves its objects at the {@code Field} call) and its call is recorded as unresolved.
     */
    private void staticFieldBase(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        if (invoke.getResult() == null || call.getArgs().size() != 1) {
            return;
        }
        if (isStaticFieldBasePassThrough(container)) {
            // As for a pass-through: an entry method has no caller that models it (onNewCSMethod checks the other
            // order), and a method reached by an unmodelled call edge has its own base (activate).
            if (this.isEntry(container)) {
                this.unmodelledCallees.add(container);
            }
            if (!this.unmodelledCallees.contains(container)) {
                this.deferredStaticBases
                        .computeIfAbsent(container, key -> new ArrayList<>())
                        .add(invoke);
                return;
            }
        }
        this.addStaticBase(invoke, call, container);
    }

    /** Whether a method is {@code sun.misc.Unsafe#staticFieldBase}, whose call inside only passes its parameter on. */
    private static boolean isStaticFieldBasePassThrough(final JMethod method) {
        return method.getDeclaringClass().getName().equals(SUN_UNSAFE)
                && method.getName().equals(STATIC_FIELD_BASE);
    }

    /**
     * Registers the mock object a call of {@code Unsafe#staticFieldBase(Field)} returns in every context its method
     * gets from now on, with the classes its argument names.
     */
    private StaticBase addStaticBase(final Invoke invoke, final InvokeInstanceExp call, final JMethod container) {
        final Var result = Objects.requireNonNull(invoke.getResult(), "checked by staticFieldBase");
        final Solver current = CallGraphDump.require(this.solver);
        final Obj base = current.getHeapModel()
                .getMockObj(
                        STATIC_BASE, invoke, current.getTypeSystem().getClassType(Object.class.getName()), container);
        final Var field = call.getArgs().get(0);
        List<JClass> owners = owners(field, container, new HashSet<>());
        FieldOwners open = null;
        if (owners == null
                && isReflectionFieldAccessor(container.getDeclaringClass().getName())) {
            owners = List.of();
            this.sites.addUnresolved(invoke);
        } else if (owners == null
                && isUnsafeClassName(container.getDeclaringClass().getName())) {
            open = new FieldOwners();
        }
        final StaticBase site = new StaticBase(invoke, result, base, owners, open);
        this.bases.put(base, site);
        this.staticBases.computeIfAbsent(container, key -> new ArrayList<>()).add(site);
        if (open != null) {
            this.watchFieldObjects(site, field);
        }
        return site;
    }

    /**
     * Makes an open static field base stand for the classes of the {@code Field} objects a variable holds in any
     * context: those it holds now and those it gets later ({@link #onNewPointsToSet}).
     */
    private void watchFieldObjects(final StaticBase site, final Var field) {
        this.accessesOf(field).fieldOf.add(site);
        for (final CSVar held :
                CallGraphDump.require(this.solver).getCSManager().getCSVarsOf(field)) {
            final PointsToSet pts = held.getPointsToSet();
            if (pts != null) {
                this.addFieldObjects(held.getContext(), pts, List.of(site));
            }
        }
    }

    /**
     * Adds the classes some {@code Field} objects of a variable in a context name to the open static field bases of
     * that variable ({@link FieldOwners}): the declaring classes of the members each object stands for, now and, for a
     * lazy member placeholder, when its members grow ({@link MemberObjs#forEachMember}). An object that is no member
     * object stands for the classes its field {@code Field#clazz} names ({@link #watchClazz}).
     */
    private void addFieldObjects(final Context context, final PointsToSet pts, final List<StaticBase> open) {
        for (final CSObj object : pts) {
            for (final StaticBase site : open) {
                if (CSObjs.hasDescriptor(object, UNKNOWN_FIELD)) {
                    // A Field of a class the analysis cannot name (option unsafe-offset-universe): any class.
                    this.standForEveryClass(site, object + ", a Field of a class the analysis cannot name");
                } else if (MemberObjs.isMemberObj(object)) {
                    MemberObjs.forEachMember(
                            context, site.site(), object, member -> this.growOwners(site, member.getDeclaringClass()));
                } else {
                    this.watchClazz(site, object);
                }
            }
        }
    }

    /**
     * Makes an open static field base stand for the classes a {@code Field} object that is no member object names in
     * its field {@code Field#clazz}, and for those of the {@code Field} objects in its field {@code Field#root}: the
     * objects these fields hold now and get later flow into two variables of the watch ({@link #onNewPointsToSet}),
     * one pair per object. A copy ({@code Field#copy}) gets its root's {@code clazz} when it is made, and its root is
     * the object it was made of, a member object to the analysis, so the root adds the class a copy of a member object
     * names although no constructor of the analysis set its {@code clazz}; the union keeps the {@code Class} objects
     * that reach the copy's {@code clazz} in any other way. An object of another type, or a JDK without
     * {@code Field#clazz}, names no class.
     */
    private void watchClazz(final StaticBase site, final CSObj object) {
        final ClazzWatch known = this.clazzWatches.get(object);
        if (known != null) {
            this.addWatchSite(known, site);
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final JClass fieldClass = current.getHierarchy().getJREClass(REFLECT_FIELD);
        final JField clazz = fieldClass == null ? null : fieldClass.getDeclaredField(FIELD_CLAZZ);
        if (fieldClass == null
                || clazz == null
                || !object.getObject().getType().getName().equals(REFLECT_FIELD)) {
            this.unresolvedField(site, object + ", which has no field " + REFLECT_FIELD + "#" + FIELD_CLAZZ);
            return;
        }
        final CSManager manager = current.getCSManager();
        final Context empty = current.getContextSelector().getEmptyContext();
        final JField root = fieldClass.getDeclaredField(FIELD_ROOT);
        final int number = this.clazzWatches.size();
        final ClazzWatch watch = new ClazzWatch(
                object,
                new Var(site.site().getContainer(), "%clazz" + number, clazz.getType(), -1),
                root == null ? null : new Var(site.site().getContainer(), "%root" + number, root.getType(), -1),
                new ArrayList<>(List.of(site)));
        this.clazzWatches.put(object, watch);
        this.clazzWatchesByVar.put(watch.clazz(), watch);
        current.addPFGEdge(
                manager.getInstanceField(object, clazz),
                manager.getCSVar(empty, watch.clazz()),
                FlowKind.INSTANCE_LOAD);
        final Var rootVar = watch.root();
        if (root != null && rootVar != null) {
            this.clazzWatchesByVar.put(rootVar, watch);
            current.addPFGEdge(
                    manager.getInstanceField(object, root), manager.getCSVar(empty, rootVar), FlowKind.INSTANCE_LOAD);
        }
    }

    /**
     * Adds an open static field base to an existing watch: the objects to come reach the base through the watch's
     * sites, those its two variables hold already only now.
     */
    private void addWatchSite(final ClazzWatch known, final StaticBase site) {
        if (known.sites().contains(site)) {
            return;
        }
        known.sites().add(site);
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context empty = current.getContextSelector().getEmptyContext();
        this.addClazzObjects(known, current.getPointsToSetOf(manager.getCSVar(empty, known.clazz())), List.of(site));
        final Var root = known.root();
        if (root != null) {
            this.addFieldObjects(empty, current.getPointsToSetOf(manager.getCSVar(empty, root)), List.of(site));
        }
    }

    /**
     * Adds the classes some {@code Class} objects of a watched {@code Field#clazz} name to some of the watch's bases. A
     * primitive type's {@code Class} object names a class that declares no field, so it adds none; any other one that
     * names no class (the unknown class of the reflection model: a class named only when the program runs, a phantom
     * or an array class the model does not follow) makes them stand for every class ({@link #standForEveryClass}).
     */
    private void addClazzObjects(final ClazzWatch watch, final PointsToSet pts, final List<StaticBase> targets) {
        for (final CSObj object : pts) {
            final JClass named = CSObjs.toClass(object);
            if (named == null && CSObjs.toType(object) instanceof PrimitiveType) {
                continue;
            }
            for (final StaticBase site : List.copyOf(targets)) {
                if (named != null) {
                    this.growOwners(site, named);
                } else {
                    this.standForEveryClass(site, watch.field() + ", whose clazz names no Class: " + object);
                }
            }
        }
    }

    /**
     * At the fixpoint, refuses the run for an open static field base that an access reached and that may stand for a
     * {@code Field} object that is no member object and names no class ({@link #namesAClass}): no {@code Class}
     * object reached its {@code Field#clazz}, and no member object nor a {@code Field} object that names a class its
     * {@code Field#root}, so the class it names is lost to the analysis. A solve stopped by its time limit has no
     * fixpoint, so it is not checked.
     */
    private void refuseClazzlessFields() {
        final Solver current = CallGraphDump.require(this.solver);
        if (current.isStoppedByTimeLimit()) {
            return;
        }
        for (final ClazzWatch watch : this.clazzWatches.values()) {
            if (this.namesAClass(current, watch, new HashSet<>())) {
                continue;
            }
            for (final StaticBase site : watch.sites()) {
                final FieldOwners open = Objects.requireNonNull(site.open(), "an open base");
                if (!open.applied.isEmpty() && open.unresolved == null && !open.everyClass) {
                    open.unresolved = watch.field() + ", its clazz field holds no Class object and its root no Field"
                            + " object that names a class";
                    throw refusedUnnamedBase(site);
                }
            }
        }
    }

    /**
     * Whether a watched {@code Field} object names a class at the fixpoint: its {@code Field#clazz} holds a
     * {@code Class} object, or its {@code Field#root} a member object or a watched object that names a class. An object
     * met again on the way (a cycle of roots) names none through that way.
     */
    private boolean namesAClass(final Solver current, final ClazzWatch watch, final Set<CSObj> visiting) {
        final CSManager manager = current.getCSManager();
        final Context empty = current.getContextSelector().getEmptyContext();
        if (!current.getPointsToSetOf(manager.getCSVar(empty, watch.clazz())).isEmpty()) {
            return true;
        }
        final Var root = watch.root();
        if (root == null || !visiting.add(watch.field())) {
            return false;
        }
        for (final CSObj object : current.getPointsToSetOf(manager.getCSVar(empty, root))) {
            if (MemberObjs.isMemberObj(object)) {
                return true;
            }
            final ClazzWatch rootWatch = this.clazzWatches.get(object);
            if (rootWatch != null && this.namesAClass(current, rootWatch, visiting)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Makes an open static field base stand for every class, as a {@code Field} object it may stand for names a class
     * the analysis cannot name: the reference static fields of every class of the world, and one pointer for those of
     * the classes outside it ({@link #outsideStatics}), so that an object stored through one such base reaches a load
     * through another whatever the field's type. Sound: the unnamed class is one of these, and a superset of classes
     * only adds fields. The classes the reflection model adds to the world while it runs are lambda classes, which
     * declare no field. The base's summaries that exist already are linked to the added fields first, and the accesses
     * that reached it are applied again; after that, a class more adds nothing ({@link #growOwners}).
     */
    private void standForEveryClass(final StaticBase site, final String reason) {
        final FieldOwners open = Objects.requireNonNull(site.open(), "an open base");
        if (open.everyClass) {
            return;
        }
        open.everyClass = true;
        logInfo("static field base of " + site.site().getContainer().getSignature() + " line "
                + site.site().getLineNumber() + " (" + site.site().getMethodRef() + ") stands for every class: "
                + reason);
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final List<Pointer> added = new ArrayList<>();
        for (final JClass owner : this.staticReferenceClasses(current)) {
            if (open.owners.add(owner)) {
                for (final JField field :
                        this.staticReferenceFields.computeIfAbsent(owner, VarHandlePlugin::staticFields)) {
                    added.add(manager.getStaticField(field));
                }
            }
        }
        added.add(outsideStatics(current, manager));
        this.linkAndReapply(current, manager, open, added);
    }

    /** The classes of the world that declare a reference static field, found once. */
    private List<JClass> staticReferenceClasses(final Solver current) {
        List<JClass> classes = this.staticReferenceClasses;
        if (classes == null) {
            final List<JClass> found = new ArrayList<>();
            current.getHierarchy().allClasses().forEach(type -> {
                if (!this.staticReferenceFields
                        .computeIfAbsent(type, VarHandlePlugin::staticFields)
                        .isEmpty()) {
                    found.add(type);
                }
            });
            classes = List.copyOf(found);
            this.staticReferenceClasses = classes;
        }
        return classes;
    }

    /** The one pointer of the static fields of the classes outside the analysed world. */
    private static Pointer outsideStatics(final Solver current, final CSManager manager) {
        return manager.getMockPointer(OUTSIDE_STATICS, OUTSIDE_STATICS, objectType(current));
    }

    /**
     * Adds a class to an open static field base and applies the coarse accesses that reached the base before again,
     * so that they reach the static fields of the class too: the base's summaries that exist already are linked to
     * those fields first, as a summary is linked to its contents only when it is made. A base that stands for every
     * class has every class already.
     */
    private void growOwners(final StaticBase site, final JClass owner) {
        final FieldOwners open = Objects.requireNonNull(site.open(), "an open base");
        if (open.everyClass || !open.owners.add(owner) || open.applied.isEmpty()) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final List<Pointer> added = new ArrayList<>();
        for (final JField field : this.staticReferenceFields.computeIfAbsent(owner, VarHandlePlugin::staticFields)) {
            added.add(manager.getStaticField(field));
        }
        this.linkAndReapply(current, manager, open, added);
    }

    /**
     * Links the summaries of the objects of an open static field base that exist already to some contents added to
     * the base, and applies the accesses that reached the base again.
     */
    private void linkAndReapply(
            final Solver current, final CSManager manager, final FieldOwners open, final List<Pointer> added) {
        if (open.applied.isEmpty()) {
            return;
        }
        final Set<CSObj> objects = new LinkedHashSet<>();
        open.applied.forEach(applied -> objects.add(applied.object()));
        for (final CSObj object : objects) {
            this.linkExistingSummaries(current, manager, object, added, false);
            if (this.sunMiscFilter != null) {
                this.linkExistingSummaries(current, manager, object, this.sunMiscVisible(added), true);
            }
        }
        this.reapply(current, manager, open);
    }

    /**
     * Marks an open static field base as standing for a class the analysis cannot name, from the text of an object of
     * its argument that names none, and applies the accesses that reached it again, which refuses the run.
     */
    private void unresolvedField(final StaticBase site, final String object) {
        final FieldOwners open = Objects.requireNonNull(site.open(), "an open base");
        if (open.unresolved != null) {
            return;
        }
        open.unresolved = object;
        final Solver current = CallGraphDump.require(this.solver);
        this.reapply(current, current.getCSManager(), open);
    }

    /** Applies every coarse access that reached an open static field base again, with the base's present classes. */
    private void reapply(final Solver current, final CSManager manager, final FieldOwners open) {
        for (final Applied applied : List.copyOf(open.applied)) {
            this.applyCoarseTo(current, manager, applied.context(), applied.object(), applied.accesses());
        }
    }

    /**
     * Links the summaries an object has already (those of the {@code sun.misc.Unsafe} accesses when {@code sunMisc})
     * to more of its contents, as {@link #storedSummary} and {@link #loadedSummary} link them when they are made.
     */
    private void linkExistingSummaries(
            final Solver current,
            final CSManager manager,
            final CSObj object,
            final List<Pointer> contents,
            final boolean sunMisc) {
        if ((sunMisc ? this.sunMiscStoredSummaries : this.storedSummaries).contains(object)) {
            this.linkStored(
                    current,
                    manager.getMockPointer(
                            sunMisc ? SUN_MISC_STORED_SUMMARY : STORED_SUMMARY, object, objectType(current)),
                    contents);
        }
        if ((sunMisc ? this.sunMiscLoadedSummaries : this.loadedSummaries).contains(object)) {
            this.linkLoaded(
                    current,
                    manager.getMockPointer(
                            sunMisc ? SUN_MISC_LOADED_SUMMARY : LOADED_SUMMARY, object, objectType(current)),
                    contents);
        }
    }

    /**
     * Whether a mock object is the one a call of {@code Unsafe#staticFieldBase} returns: not an object of a subtype of
     * its declared type {@code Object}, only the base the static field accesses through it name.
     */
    static boolean isStaticBase(final MockObj object) {
        return STATIC_BASE.equals(object.getDescriptor());
    }

    /**
     * Whether a class, by its binary name, is one of the JDK's {@code Unsafe} field accessors of core reflection: a
     * class of the package {@code jdk.internal.reflect} named {@code Unsafe...FieldAccessorImpl}. The field access
     * such an accessor performs is the one of the {@code Field#get} or {@code Field#set} call that reached it.
     */
    static boolean isReflectionFieldAccessor(final String className) {
        if (!className.startsWith(REFLECT_PACKAGE)) {
            return false;
        }
        final String simpleName = className.substring(REFLECT_PACKAGE.length());
        return simpleName.indexOf('.') < 0
                && simpleName.startsWith(ACCESSOR_PREFIX)
                && simpleName.endsWith(ACCESSOR_SUFFIX);
    }

    /**
     * The classes declaring the field a variable of a method may hold: every definition must be, through copies and
     * casts, a field lookup of a constant class ({@link #fieldOwner}); null otherwise, as for a parameter. A variable
     * seen again on the way (a cycle of copies) adds no class.
     */
    private static @Nullable List<JClass> owners(final Var variable, final JMethod method, final Set<Var> visiting) {
        if (isParameter(variable, method)) {
            // Its value on entry is no definition: it may name a field of any class, even when the method assigns it.
            return null;
        }
        if (!visiting.add(variable)) {
            return List.of();
        }
        final List<JClass> owners = new ArrayList<>();
        boolean defined = false;
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                defined = true;
                final List<JClass> found = switch (definition) {
                    case Copy copy -> owners(copy.getRValue(), method, visiting);
                    case Cast cast -> owners(cast.getRValue().getValue(), method, visiting);
                    case Invoke lookup -> fieldOwner(lookup);
                    default -> null;
                };
                if (found == null) {
                    return null;
                }
                owners.addAll(found);
            }
        }
        return defined ? List.copyOf(owners) : null;
    }

    /**
     * The class declaring the field a call of {@code Class#getDeclaredField} on a constant class finds (that class), or
     * of {@code Class#getField} on a constant class with a constant name (the public field the JVM finds in the class,
     * its superinterfaces, then its superclass); null for any other call, or when no such field exists.
     */
    private static @Nullable List<JClass> fieldOwner(final Invoke lookup) {
        if (!(lookup.getInvokeExp() instanceof InvokeInstanceExp call)
                || !call.getMethodRef().getDeclaringClass().getName().equals(CLASS)
                || call.getArgs().size() != 1
                || !(classConstant(call.getBase()) instanceof ClassType type)
                || type.getJClass() == null) {
            return null;
        }
        final JClass owner = type.getJClass();
        final String name = call.getMethodRef().getName();
        if (name.equals(GET_DECLARED_FIELD)) {
            return List.of(owner);
        }
        final String fieldName = stringConstant(call.getArgs().get(0));
        if (!name.equals(GET_FIELD) || fieldName == null) {
            return null;
        }
        final JField field = unambiguousPublicField(owner, fieldName);
        return field == null ? null : List.of(field.getDeclaringClass());
    }

    /** The public field {@code Class#getField} finds by name, or null when there is none or the name is ambiguous. */
    private static @Nullable JField unambiguousPublicField(final JClass type, final String name) {
        try {
            return publicField(type, name);
        } catch (final AmbiguousMemberException ambiguous) {
            // Several fields of that name (legal in a class file): the owner is not named, the base stays unknown.
            return null;
        }
    }

    /** The public field {@code Class#getField} finds by name: declared, in a superinterface, then in the superclass. */
    private static @Nullable JField publicField(final JClass type, final String name) {
        final JField declared = type.getDeclaredField(name);
        if (declared != null && declared.isPublic()) {
            return declared;
        }
        for (final JClass implemented : type.getInterfaces()) {
            final JField found = publicField(implemented, name);
            if (found != null) {
                return found;
            }
        }
        final JClass parent = type.getSuperClass();
        return parent == null ? null : publicField(parent, name);
    }

    @Override
    public void onNewPointsToSet(final CSVar csVar, final PointsToSet pts) {
        if (this.watchedCount > 0) {
            this.checkWatched(csVar);
        }
        final ClazzWatch watch = this.clazzWatchesByVar.get(csVar.getVar());
        if (watch != null) {
            if (csVar.getVar().equals(watch.clazz())) {
                this.addClazzObjects(watch, pts, watch.sites());
            } else {
                this.addFieldObjects(csVar.getContext(), pts, List.copyOf(watch.sites()));
            }
        }
        this.feedSiteArguments(csVar, pts);
        this.feedDeserializable(csVar, pts);
        if (this.fills != null) {
            this.fills.newObjects(csVar, pts);
        }
        final Accesses base = this.accessesByBase.get(csVar.getVar());
        if (base != null) {
            this.applyAccesses(base, csVar, pts);
        }
    }

    /** Applies the accesses on a base to its new objects. */
    private void applyAccesses(final Accesses base, final CSVar csVar, final PointsToSet pts) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context context = csVar.getContext();
        if (!base.coarse.isEmpty()) {
            this.applyCoarse(current, manager, context, pts, base.coarse);
            this.countBase(base, pts.size());
        }
        if (!base.precise.isEmpty()) {
            this.applyPrecise(current, manager, context, pts, base.precise);
        }
        if (!base.serial.isEmpty()) {
            this.applySerial(current, manager, csVar, pts, base.serial);
        }
        if (!base.updater.isEmpty()) {
            this.applyUpdater(current, manager, context, pts, base.updater);
        }
        if (!base.fieldOf.isEmpty()) {
            this.addFieldObjects(context, pts, base.fieldOf);
        }
        this.universeObjects(context, base, pts);
    }

    /**
     * The filter of option {@code serial-stores-deserializable} for an analysis whose rule options set it, else null.
     */
    private static @Nullable DeserializableValues deserializableValues(final Solver current, final List<String> rules) {
        return rules.contains(CallGraphRun.SERIAL_STORES_DESERIALIZABLE_OPTION)
                ? new DeserializableValues(current)
                : null;
    }

    /** Hands new objects of a variable to option {@code serial-stores-deserializable} while it is on. */
    private void feedDeserializable(final CSVar csVar, final PointsToSet pts) {
        final DeserializableValues filter = this.deserializable;
        if (filter != null) {
            filter.newObjects(csVar, pts);
        }
    }

    /** Hands new objects of a watched variable to option {@code unsafe-offset-universe}. */
    private void universeObjects(final Context context, final Accesses base, final PointsToSet pts) {
        // By index: called for every new points-to set of every watched variable, so no iterator.
        for (int index = 0; index < base.fieldLookups.size(); index++) {
            this.universeLookup(context, base.fieldLookups.get(index), pts);
        }
    }

    /**
     * Feeds the site models of an arguments variable in its context from the arrays it newly holds; with no site model
     * (the option off) only the emptiness check runs.
     */
    private void feedSiteArguments(final CSVar csVar, final PointsToSet pts) {
        if (this.siteArguments.isEmpty()) {
            return;
        }
        final List<SiteModel> models = this.siteArguments.get(csVar);
        if (models == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        for (final SiteModel model : models) {
            this.feedArrays(current, manager, model, csVar.getContext(), pts);
        }
    }

    /** Registers the watched parameter of a reached method of {@code jdk.internal.misc.Unsafe} (once per method). */
    private void watchParameter(final JMethod method) {
        if (!method.getDeclaringClass().getName().equals(UNSAFE)) {
            return;
        }
        final Integer index = WATCHED_PARAMETERS.get(method.getName());
        // An overload of a watched name past the slots stays unwatched (a diagnostic only, so nothing is lost).
        if (index == null
                || index >= method.getParamCount()
                || this.watchedMethods.size() == this.watched.length
                || !this.watchedMethods.add(method)) {
            return;
        }
        this.watched[this.watchedCount] = method.getIR().getParam(index);
        this.watchedCount++;
    }

    /**
     * Logs the pointer flow in-edges of a watched parameter (once) when its points-to set in one context first exceeds
     * the watched size; the parameter is then no longer watched.
     */
    private void checkWatched(final CSVar csVar) {
        final Var variable = csVar.getVar();
        for (int slot = 0; slot < this.watchedCount; slot++) {
            if (!variable.equals(this.watched[slot])) {
                continue;
            }
            final PointsToSet pts = csVar.getPointsToSet();
            if (pts == null || pts.size() <= this.watchedLogSize) {
                return;
            }
            this.watchedCount--;
            // The slot past the count keeps a stale reference to a small variable the analysis holds anyway.
            this.watched[slot] = this.watched[this.watchedCount];
            this.logInEdges(csVar, pts.size());
            return;
        }
    }

    /**
     * Logs every pointer flow edge into a pointer, with its source, kind and the source's set size. The graph keeps out
     * edges only, so this scans every pointer once.
     */
    private void logInEdges(final CSVar target, final int size) {
        final CSManager manager = CallGraphDump.require(this.solver).getCSManager();
        final List<PointerFlowEdge> in = manager.pointers()
                .flatMap(pointer -> pointer.getOutEdges().stream())
                .filter(edge -> edge.target().equals(target))
                .toList();
        diagnose(
                "watched Unsafe parameter {0} of {1} exceeded {2,number,#} objects ({3,number,#}) after {4,number,#} s:"
                        + " {5,number,#} pointer flow in-edges",
                target.getVar().getName(),
                target.getVar().getMethod().getSignature(),
                this.watchedLogSize,
                size,
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - this.started),
                in.size());
        for (final PointerFlowEdge edge : in) {
            final PointsToSet sourceSet = edge.source().getPointsToSet();
            diagnose(
                    "in-edge of watched Unsafe parameter {0} of {1}: {2} from {3} ({4,number,#} objects)",
                    target.getVar().getName(),
                    target.getVar().getMethod().getSignature(),
                    edge.kind(),
                    edge.source(),
                    sourceSet == null ? 0 : sourceSet.size());
        }
    }

    /**
     * Whether an offset variable of a method of the serialization field reflector is, through copies, only ever an
     * element of one of the reflector's own field offset arrays ({@link #SERIAL_KEYS}) read from {@code this}. Any other
     * definition, a parameter, or a method of another class answers false and keeps the access coarse.
     */
    private boolean isSerialFieldAccess(final Var offset, final JMethod method, final Set<Var> visiting) {
        if (method.isStatic()
                || !method.getDeclaringClass().getName().equals(SERIAL_REFLECTOR)
                || isParameter(offset, method)) {
            return false;
        }
        if (!visiting.add(offset)) {
            return true;
        }
        final MethodIndex index = this.index(method);
        final List<DefinitionStmt<?, ?>> definitions = index.definitions(offset);
        if (definitions.isEmpty()) {
            return false;
        }
        for (final DefinitionStmt<?, ?> definition : definitions) {
            final boolean keys = switch (definition) {
                case Copy copy -> this.isSerialFieldAccess(copy.getRValue(), method, visiting);
                case LoadArray load -> isSerialKeys(load.getArrayAccess().getBase(), method, index);
                default -> false;
            };
            if (!keys) {
                return false;
            }
        }
        return true;
    }

    /** Whether every definition of an array variable is a load of one of the reflector's key arrays from this. */
    private static boolean isSerialKeys(final Var array, final JMethod method, final MethodIndex index) {
        final List<DefinitionStmt<?, ?>> definitions = index.definitions(array);
        if (definitions.isEmpty() || isParameter(array, method)) {
            return false;
        }
        final Var self = method.getIR().getThis();
        for (final DefinitionStmt<?, ?> definition : definitions) {
            if (!(definition instanceof LoadField load)
                    || !(load.getFieldAccess() instanceof InstanceFieldAccess access)
                    || !access.getBase().equals(self)
                    || !SERIAL_KEYS.contains(load.getFieldRef().getName())
                    || !load.getFieldRef().getDeclaringClass().getName().equals(SERIAL_REFLECTOR)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Adds the flows of the serialization field reflector's accesses of one variable into and out of the serializable
     * reference fields of each new object ({@link #serialFields}); each flow passes only what its receiver can hold. A
     * static field base keeps the coarse model, as for a field offset. Under option {@code serial-fills-created} a store
     * waits until its object is one the stream made ({@link SerialFills}).
     */
    private void applySerial(
            final Solver current,
            final CSManager manager,
            final CSVar base,
            final PointsToSet pts,
            final List<Coarse> accesses) {
        final Context context = base.getContext();
        final SerialFills created = this.fills;
        for (final CSObj object : pts) {
            if (this.bases.containsKey(object.getObject())) {
                this.applyCoarseTo(current, manager, context, object, accesses);
                continue;
            }
            final boolean stores = created == null || created.fills(base, accesses, object);
            this.connectSerialObject(current, manager, context, object, accesses, stores);
        }
    }

    /** Fills an object the stream made that a store's variable held before ({@link SerialFills.Filler}). */
    private void fillSerial(final CSVar base, final List<Coarse> accesses, final CSObj object) {
        final Solver current = CallGraphDump.require(this.solver);
        this.connectSerialObject(current, current.getCSManager(), base.getContext(), object, accesses, true);
    }

    /** Adds the flows of the reflector's accesses into and out of one object's fields, those of stores only if asked. */
    private void connectSerialObject(
            final Solver current,
            final CSManager manager,
            final Context context,
            final CSObj object,
            final List<Coarse> accesses,
            final boolean stores) {
        if (!(object.getObject().getType() instanceof ClassType type)) {
            return;
        }
        final List<JField> serializable =
                this.serialFields.computeIfAbsent(type.getJClass(), key -> this.serialFields(key, current));
        for (final JField field : serializable) {
            final Pointer target = manager.getInstanceField(object, field);
            for (final Coarse access : accesses) {
                if (stores || access.stored().isEmpty()) {
                    this.connectSerialField(current, manager, context, target, access);
                }
            }
        }
    }

    /**
     * Adds the flows of one serialization field reflector access into and out of one field: as {@link #connectField},
     * but under option {@code serial-stores-deserializable} each stored value comes through its kept pointer
     * ({@link DeserializableValues}), which holds only what deserialization can store.
     */
    private void connectSerialField(
            final Solver current,
            final CSManager manager,
            final Context context,
            final Pointer target,
            final Coarse access) {
        final DeserializableValues filter = this.deserializable;
        if (filter == null || access.stored().isEmpty()) {
            this.connectField(current, manager, context, target, access.stored(), access.loaded());
            return;
        }
        this.writes().stored(target);
        for (final Var value : access.stored()) {
            current.addPFGEdge(
                    new PointerFlowEdge(
                            FlowKind.INSTANCE_STORE, filter.keptOf(manager, manager.getCSVar(context, value)), target),
                    target.getType());
        }
        this.connectField(current, manager, context, target, List.of(), access.loaded());
    }

    /**
     * The fields the JDK's serialization field reflector may read or write on an instance of a class: of the class and
     * each superclass that is {@code Serializable}, the reference fields of {@link #declaredSerialFields}. A class that
     * may be serializable through a supertype the analysis does not know (a phantom), or every class when
     * {@code Serializable} itself is unknown, counts as serializable. An array, and a class that is not serializable,
     * has none.
     */
    private List<JField> serialFields(final @Nullable JClass type, final Solver current) {
        final TypeSystem types = current.getTypeSystem();
        final ClassType serializable = types.getClassType(SERIALIZABLE);
        final List<JField> result = new ArrayList<>();
        for (JClass declaring = type; declaring != null; declaring = declaring.getSuperClass()) {
            if (serializable == null
                    || types.isSubtype(serializable, declaring.getType())
                    || hasUnknownSupertype(declaring, new HashSet<>())) {
                result.addAll(this.declaredSerialFields(declaring, current.getHierarchy()));
            }
        }
        return List.copyOf(result);
    }

    /** Tells a field that the class's list of its serial fields does not name. */
    private void tellNotNamed(final JClass type, final JField persistent, final JField field) {
        CallGraphDump.require(this.solver)
                .getLeftOut()
                .add(
                        CallGraphRun.SERIAL_FIELDS_CLOSURE_OPTION,
                        Objects.requireNonNull(type.getClinit(), "its initialiser stores the field"),
                        Objects.requireNonNull(
                                SerialPersistentFields.onlyInitialiserStore(persistent), "the store that was read"),
                        field);
    }

    /**
     * The non-static reference fields one class declares that its serialization field reflector may hold, after the
     * JDK 25 {@code ObjectStreamClass#getSerialFields}: without a private static final {@code serialPersistentFields},
     * the non-transient ones; with one whose value {@link SerialPersistentFields} reads, those whose name, and type when
     * the entry names a class constant, an entry matches (transient or not); with one whose value is not read, or
     * several fields of that name, all of them.
     */
    private List<JField> declaredSerialFields(final JClass type, final ClassHierarchy hierarchy) {
        final List<JField> result = new ArrayList<>();
        final JField persistent;
        try {
            persistent = type.getDeclaredField(SERIAL_PERSISTENT_FIELDS);
        } catch (final AmbiguousMemberException ambiguous) {
            // Several fields of that name (legal in a class file): whichever the JDK finds, every field stays.
            addReferenceFields(type, true, result);
            return result;
        }
        if (persistent == null || !isReadBySerialization(persistent)) {
            addReferenceFields(type, false, result);
            return result;
        }
        // The JDK ignores a record's serialPersistentFields (default fields); a class that may be one keeps every
        // field.
        final List<SerialPersistentFields.Entry> entries = mayBeRecord(type)
                ? null
                : this.persistentEntries
                        .computeIfAbsent(
                                persistent,
                                field -> SerialPersistentFields.read(field, hierarchy, this.serialFieldsClosure))
                        .orElse(null);
        if (entries == null) {
            addReferenceFields(type, true, result);
            return result;
        }
        this.addListedFields(type, persistent, entries, result);
        return result;
    }

    /** Adds the reference fields the class's list of its serial fields names, and tells the others. */
    private void addListedFields(
            final JClass type,
            final JField persistent,
            final List<SerialPersistentFields.Entry> entries,
            final List<JField> result) {
        for (final JField field : type.getDeclaredFields()) {
            if (!field.isStatic() && field.getType() instanceof ReferenceType) {
                if (isNamed(field, entries)) {
                    result.add(field);
                } else if (this.serialFieldsClosure) {
                    this.tellNotNamed(type, persistent, field);
                }
            }
        }
    }

    /**
     * Whether the JDK reads a declared {@code serialPersistentFields}: only with the modifiers private, static and
     * final ({@code ObjectStreamClass#getDeclaredSerialFields}).
     */
    private static boolean isReadBySerialization(final JField persistent) {
        return persistent.isPrivate() && persistent.isStatic() && persistent.isFinal();
    }

    /**
     * Whether a class may be a record, whose {@code serialPersistentFields} the JDK ignores: its superclass is
     * {@code java.lang.Record} (the {@code Record} attribute is not checked, which keeps more fields).
     */
    private static boolean mayBeRecord(final JClass type) {
        final JClass parent = type.getSuperClass();
        return parent != null && parent.getName().equals(Record.class.getName());
    }

    /** Adds the non-static reference fields a class declares, the transient ones only when asked. */
    private static void addReferenceFields(final JClass type, final boolean transients, final List<JField> result) {
        for (final JField field : type.getDeclaredFields()) {
            if (!field.isStatic()
                    && field.getType() instanceof ReferenceType
                    && (transients || !Modifier.hasTransient(field.getModifiers()))) {
                result.add(field);
            }
        }
    }

    /**
     * Whether an entry of {@code serialPersistentFields} names a field: the JDK binds an entry to the declared field of
     * its name when the field's type is the entry's type.
     */
    private static boolean isNamed(final JField field, final List<SerialPersistentFields.Entry> entries) {
        for (final SerialPersistentFields.Entry entry : entries) {
            if (entry.name().equals(field.getName())
                    && (entry.type() == null || entry.type().equals(field.getType()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a class may implement {@code Serializable} through a supertype the analysis does not know: a phantom class
     * or interface among its supertypes, or a superclass chain that ends before {@code java.lang.Object}.
     */
    static boolean hasUnknownSupertype(final JClass type, final Set<JClass> visited) {
        if (!visited.add(type)) {
            return false;
        }
        if (type.isPhantom()) {
            return true;
        }
        final JClass parent = type.getSuperClass();
        if (parent == null && !type.isInterface() && !type.getName().equals(Object.class.getName())) {
            return true;
        }
        if (parent != null && hasUnknownSupertype(parent, visited)) {
            return true;
        }
        for (final JClass implemented : type.getInterfaces()) {
            if (hasUnknownSupertype(implemented, visited)) {
                return true;
            }
        }
        return false;
    }

    /** Adds the flows of coarse accesses of one variable into and out of the contents of its new objects. */
    private void applyCoarse(
            final Solver current,
            final CSManager manager,
            final Context context,
            final PointsToSet pts,
            final List<Coarse> accesses) {
        for (final CSObj object : pts) {
            this.applyCoarseTo(current, manager, context, object, accesses);
        }
    }

    /** Every variable of coarse accesses in every context, with the objects it holds and its accesses. */
    private List<UnifiedSummaryGraphCheck.Arrival> arrivals(final CSManager manager) {
        final List<UnifiedSummaryGraphCheck.Arrival> arrivals = new ArrayList<>();
        this.accessesByBase.forEach((base, accesses) -> {
            if (!accesses.coarse.isEmpty()) {
                for (final CSVar variable : manager.getCSVarsOf(base)) {
                    arrivals.add(new UnifiedSummaryGraphCheck.Arrival(
                            variable.getContext(), variable.getObjects(), List.copyOf(accesses.coarse)));
                }
            }
        });
        return arrivals;
    }

    /** Adds the flows of coarse accesses of one variable into and out of the contents of one of its objects. */
    private void applyCoarseTo(
            final Solver current,
            final CSManager manager,
            final Context context,
            final CSObj object,
            final List<Coarse> accesses) {
        final StaticBase base = this.bases.get(object.getObject());
        final FieldOwners open = base != null ? base.open() : null;
        if (open != null) {
            // Applied again with the classes the base names later (growOwners).
            open.applied.add(new Applied(context, object, List.copyOf(accesses)));
        }
        final List<Pointer> contents =
                base != null ? this.staticContents(base, manager) : this.contents(object, manager);
        if (this.sunMiscFilter == null) {
            this.applyContents(current, manager, context, object, contents, accesses, false);
            return;
        }
        final List<Coarse> sunMisc = new ArrayList<>();
        final List<Coarse> other = new ArrayList<>();
        for (final Coarse access : accesses) {
            (isSunMisc(access) ? sunMisc : other).add(access);
        }
        if (!other.isEmpty()) {
            this.applyContents(current, manager, context, object, contents, other, false);
        }
        if (!sunMisc.isEmpty()) {
            this.applySunMisc(current, manager, context, object, base == null, contents, sunMisc);
        }
    }

    /**
     * Adds the flows of coarse {@code sun.misc.Unsafe} accesses into and out of one object (option
     * {@code unsafe-sun-misc-offsets}): through the universe of option {@code unsafe-offset-universe} on an object
     * that is no array and no static field base ({@code plain}) while that option is on, else into every visible
     * content.
     */
    private void applySunMisc(
            final Solver current,
            final CSManager manager,
            final Context context,
            final CSObj object,
            final boolean plain,
            final List<Pointer> contents,
            final List<Coarse> sunMisc) {
        final OffsetUniverse offsets = this.universe;
        this.tellHidden(object.getObject().getType(), plain, contents, sunMisc);
        if (offsets != null && plain && object.getObject().getType() instanceof ClassType type) {
            this.applyUniverse(current, manager, offsets, context, object, type.getJClass(), contents, sunMisc);
        } else {
            this.applyContents(current, manager, context, object, this.sunMiscVisible(contents), sunMisc, true);
        }
    }

    /**
     * Adds the flows of coarse accesses into and out of the given contents of one object: through the object's
     * summaries (those of {@code sun.misc.Unsafe} accesses under option {@code unsafe-sun-misc-offsets} when
     * {@code sunMisc}) for several, directly for one.
     */
    private void applyContents(
            final Solver current,
            final CSManager manager,
            final Context context,
            final CSObj object,
            final List<Pointer> contents,
            final List<Coarse> accesses,
            final boolean sunMisc) {
        if (contents.size() > 1) {
            this.connectSummaries(current, manager, context, object, contents, accesses, sunMisc);
        } else {
            for (final Pointer target : contents) {
                this.connect(current, manager, context, target, accesses);
            }
        }
    }

    /**
     * Adds the flows of field offset accesses of one variable into and out of their fields of each new object that is
     * an instance of a class declaring or inheriting the field; each flow passes only what its receiver can hold. A
     * static field base, on which a field offset is undefined, keeps the coarse model (with its refusal of a base of
     * an unnamed class), as before field offsets were named.
     */
    private void applyPrecise(
            final Solver current,
            final CSManager manager,
            final Context context,
            final PointsToSet pts,
            final List<Precise> accesses) {
        final TypeSystem types = current.getTypeSystem();
        for (final CSObj object : pts) {
            if (this.bases.containsKey(object.getObject())) {
                for (final Precise access : accesses) {
                    this.applyCoarseTo(current, manager, context, object, List.of(access.fallback()));
                }
                continue;
            }
            final Type type = object.getObject().getType();
            for (final Precise access : accesses) {
                for (final JField field : access.fields()) {
                    if (!types.isSubtype(field.getDeclaringClass().getType(), type)) {
                        continue;
                    }
                    this.connectField(current, manager, context, manager.getInstanceField(object, field), access);
                }
            }
        }
    }

    private FinalFieldWrites writes() {
        return Objects.requireNonNull(this.writes, "the analysis starts the plugin first");
    }

    /** Adds the flows of one field offset access into and out of one instance field of an object. */
    private void connectField(
            final Solver current,
            final CSManager manager,
            final Context context,
            final Pointer target,
            final Precise access) {
        this.connectField(current, manager, context, target, access.stored(), access.loaded());
    }

    /**
     * Adds the flows of stored values into, and of one instance field of an object out to a loaded variable; a store is
     * reported to {@link FinalFieldWrites}.
     */
    private void connectField(
            final Solver current,
            final CSManager manager,
            final Context context,
            final Pointer target,
            final List<Var> stored,
            final @Nullable Var loaded) {
        if (!stored.isEmpty()) {
            this.writes().stored(target);
        }
        for (final Var value : stored) {
            current.addPFGEdge(
                    new PointerFlowEdge(FlowKind.INSTANCE_STORE, manager.getCSVar(context, value), target),
                    target.getType());
        }
        if (loaded != null) {
            current.addPFGEdge(
                    new PointerFlowEdge(FlowKind.INSTANCE_LOAD, target, manager.getCSVar(context, loaded)),
                    loaded.getType());
        }
    }

    /**
     * Adds the new objects of a variable of coarse accesses to its count and logs each of its coarse sites when the
     * count passes one of {@link #LOGGED_BASE_SIZES}.
     */
    private void countBase(final Accesses base, final int added) {
        base.objects += added;
        this.sites.addCoarseBaseObjects(added);
        while (base.logged < LOGGED_BASE_SIZES.length && base.objects >= LOGGED_BASE_SIZES[base.logged]) {
            final long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - this.started);
            for (final Coarse access : base.coarse) {
                LOG.log(
                        System.Logger.Level.INFO,
                        "coarse VarHandle/Unsafe base passed {0} objects ({1}) after {2} s: {3} line {4} stmt {5}"
                                + " ({6}){7}",
                        LOGGED_BASE_SIZES[base.logged],
                        base.objects,
                        seconds,
                        access.site().getContainer().getSignature(),
                        access.site().getLineNumber(),
                        access.site().getIndex(),
                        access.site().getMethodRef(),
                        access.elementsOnly() ? " elements only" : "");
            }
            base.logged++;
        }
    }

    /**
     * Adds the flows of the coarse accesses of one variable into and out of one field or element of its object. Each
     * flow passes only the objects the receiving field, element or variable can hold, as the JVM checks every store
     * and an access with another type throws, so that every pointer keeps the analysis's own typing.
     */
    private void connect(
            final Solver current,
            final CSManager manager,
            final Context context,
            final Pointer target,
            final List<Coarse> accesses) {
        final boolean element = target instanceof ArrayIndex;
        for (final Coarse access : accesses) {
            if (access.elementsOnly() && !element) {
                continue;
            }
            this.tellNoStore(access, target);
            if (takesStores(target)) {
                if (!access.stored().isEmpty()) {
                    this.writes().stored(target);
                }
                for (final Var value : access.stored()) {
                    current.addPFGEdge(
                            new PointerFlowEdge(storeKind(target), manager.getCSVar(context, value), target),
                            target.getType());
                    this.sites.addCoarseEdge();
                }
            }
            final Var loaded = access.loaded();
            if (loaded != null) {
                current.addPFGEdge(
                        new PointerFlowEdge(loadKind(target), target, manager.getCSVar(context, loaded)),
                        loaded.getType());
                this.sites.addCoarseEdge();
            }
        }
    }

    /**
     * Adds the flows of the coarse accesses of one variable into and out of an object of several fields (or a static
     * field base of several static fields) through the object's two summaries: each stored value flows into the
     * object's stored summary, which flows into every field, and every field flows into the object's loaded summary,
     * which flows to each loaded variable. A field and a loaded variable thereby receive exactly the objects the direct
     * flow of every access into every field gives them, as each summary flow passes only what its receiver can hold,
     * while the object's fields are linked once for all accesses. An access limited to array elements reaches nothing
     * here: an array has one pointer for its elements. With {@link UnifiedSummaries}, the objects of one unified base
     * share the summaries of the base.
     */
    private void connectSummaries(
            final Solver current,
            final CSManager manager,
            final Context context,
            final CSObj object,
            final List<Pointer> contents,
            final List<Coarse> accesses,
            final boolean sunMisc) {
        final CSObj key = this.unified == null ? object : this.unified.keyOf(object, contents);
        for (final Coarse access : accesses) {
            if (access.elementsOnly()) {
                continue;
            }
            if (!access.stored().isEmpty()) {
                // the access stores into every field of this object (the summary of a unified key links others)
                contents.forEach(this.writes()::stored);
                contents.forEach(target -> this.tellNoStore(access, target));
                final Pointer stored = this.storedSummary(current, manager, key, contents, sunMisc);
                for (final Var value : access.stored()) {
                    final Pointer source = manager.getCSVar(context, value);
                    if (this.isNewFlow(object, key, source, stored)) {
                        current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, source, stored));
                        this.sites.addCoarseEdge();
                    }
                }
            }
            final Var loaded = access.loaded();
            if (loaded != null) {
                final Pointer summary = this.loadedSummary(current, manager, key, contents, sunMisc);
                final Pointer target = manager.getCSVar(context, loaded);
                if (this.isNewFlow(object, key, summary, target)) {
                    current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, summary, target), loaded.getType());
                    this.sites.addCoarseEdge();
                }
            }
        }
    }

    /** Whether a flow between a variable and a summary is to be added ({@link UnifiedSummaries#isNew}). */
    private boolean isNewFlow(final CSObj object, final CSObj key, final Pointer source, final Pointer target) {
        return this.unified == null || this.unified.isNew(object, key, source, target);
    }

    /**
     * The stored summary of an object, linked into each of its fields the first time it is asked for; the one of the
     * {@code sun.misc.Unsafe} accesses (option {@code unsafe-sun-misc-offsets}, linked into the visible fields only)
     * when {@code sunMisc}.
     */
    private Pointer storedSummary(
            final Solver current,
            final CSManager manager,
            final CSObj object,
            final List<Pointer> contents,
            final boolean sunMisc) {
        final Pointer summary =
                manager.getMockPointer(sunMisc ? SUN_MISC_STORED_SUMMARY : STORED_SUMMARY, object, objectType(current));
        if ((sunMisc ? this.sunMiscStoredSummaries : this.storedSummaries).add(object)) {
            this.linkStored(current, summary, contents);
        }
        return summary;
    }

    /** Links a stored summary into each of some contents that takes stores. */
    private void linkStored(final Solver current, final Pointer summary, final List<Pointer> contents) {
        for (final Pointer target : contents) {
            if (takesStores(target)) {
                current.addPFGEdge(new PointerFlowEdge(storeKind(target), summary, target), target.getType());
                this.sites.addCoarseEdge();
            }
        }
    }

    /**
     * Whether a coarse access may store into a pointer: not into a static final field. Premise static-final-own-stores: no code
     * overwrites a static final field by {@code Unsafe} or native code, so such a field holds only what its own class
     * stores (a {@code VarHandle} refuses the write by its specification). Loads from it are kept.
     */
    private static boolean takesStores(final Pointer target) {
        return !(target instanceof StaticField field && field.getField().isFinal());
    }

    /** Tells a static final field that an access with a stored value does not write ({@link #takesStores}). */
    private void tellNoStore(final Coarse access, final Pointer target) {
        if (!access.stored().isEmpty() && !takesStores(target)) {
            CallGraphDump.require(this.solver).getLeftOut().add(STATIC_FINAL_STORES, access.site(), fieldOf(target));
        }
    }

    /**
     * The loaded summary of an object, linked from each of its fields the first time it is asked for; the one of the
     * {@code sun.misc.Unsafe} accesses (linked from the visible fields only) when {@code sunMisc}.
     */
    private Pointer loadedSummary(
            final Solver current,
            final CSManager manager,
            final CSObj object,
            final List<Pointer> contents,
            final boolean sunMisc) {
        final Pointer summary =
                manager.getMockPointer(sunMisc ? SUN_MISC_LOADED_SUMMARY : LOADED_SUMMARY, object, objectType(current));
        if ((sunMisc ? this.sunMiscLoadedSummaries : this.loadedSummaries).add(object)) {
            this.linkLoaded(current, summary, contents);
        }
        return summary;
    }

    /** Links each of some contents into a loaded summary. */
    private void linkLoaded(final Solver current, final Pointer summary, final List<Pointer> contents) {
        for (final Pointer target : contents) {
            current.addPFGEdge(new PointerFlowEdge(loadKind(target), target, summary));
            this.sites.addCoarseEdge();
        }
    }

    private static Type objectType(final Solver current) {
        return current.getTypeSystem().getClassType(Object.class.getName());
    }

    private static FlowKind storeKind(final Pointer target) {
        if (target instanceof ArrayIndex) {
            return FlowKind.ARRAY_STORE;
        }
        return target instanceof StaticField ? FlowKind.STATIC_STORE : FlowKind.INSTANCE_STORE;
    }

    private static FlowKind loadKind(final Pointer target) {
        if (target instanceof ArrayIndex) {
            return FlowKind.ARRAY_LOAD;
        }
        return target instanceof StaticField ? FlowKind.STATIC_LOAD : FlowKind.INSTANCE_LOAD;
    }

    /**
     * The number of objects the universe applied coarse accesses on that have a universe summary ({@code withSummary})
     * or none, the accesses on them still deferred.
     */
    private static long summarisedCount(final OffsetUniverse offsets, final boolean withSummary) {
        return offsets.summarised.values().stream()
                .flatMap(List::stream)
                .filter(object -> (offsets.stored.contains(object) || offsets.loaded.contains(object)) == withSummary)
                .count();
    }

    private void finishFills() {
        if (this.fills != null && this.streamCalls != null) {
            this.streamCalls.store();
            diagnose("serial-fills-created: {0}; {1}", this.fills.summary(), this.streamCalls.summary());
        }
    }

    private void finishUniverse(final OffsetUniverse offsets) {
        diagnose(
                "unsafe-offset-universe: {0} fields, {1} objects with universe summaries, {2} without",
                offsets.fields.size(), summarisedCount(offsets, true), summarisedCount(offsets, false));
        if (this.typedUniverseSummaries) {
            diagnose(
                    "unsafe-universe-typed-summaries: {0} stored summaries on {1} objects",
                    offsets.typed.values().stream()
                            .mapToLong(typed -> typed.summaries.size())
                            .sum(),
                    offsets.typed.size());
        }
        this.tellOutsideUniverse(offsets);
    }

    /**
     * Releases the generated statements, the coarse accesses and the static field bases. A method may receive a new
     * context and a variable new objects until the fixpoint, so they are kept until the analysis finishes.
     */
    @Override
    public void onFinish() {
        this.refuseClazzlessFields();
        this.finishUpdaters();
        final OffsetUniverse offsets = this.universe;
        if (offsets != null) {
            this.finishUniverse(offsets);
            this.universe = null;
        }
        final DeserializableValues filter = this.deserializable;
        if (filter != null) {
            diagnose(
                    "serial-stores-deserializable: {0} kept pointers, {1} resolved objects",
                    filter.keptPointers(), filter.resolvedObjects());
        }
        this.finishFills();
        diagnose(
                "Unsafe reference accesses: {0} coarse (recorded), {1} field offset, {2} element offset, {3} pass-through"
                        + " ({4} methods of them reached from unmodelled sites), {5} serialization field reflector, {6}"
                        + " inside encapsulated JDK members ({7} members of them reached by a call the JVM may take,"
                        + " {8} left only reflectively reached without setAccessible), pass-through activated:"
                        + " reflective {9,number,#} / other {10,number,#}",
                this.coarseUnsafeSites,
                this.preciseSites,
                this.elementSites,
                this.passThroughSites,
                this.activatedPassThroughs,
                this.serialSites,
                this.encapsulatedSites,
                this.activatedEncapsulated,
                this.reflectivelyReached.size(),
                this.reflectivelyActivatedPassThroughs,
                this.otherwiseActivatedPassThroughs);
        if (this.compareLoads || this.arrayElements || this.sunMiscFilter != null) {
            diagnose(
                    "Unsafe rules: {0} loads only compared left out (unsafe-compare-loads {1}), {2} accesses on a"
                            + " reference array as its elements (unsafe-array-elements {3}), unsafe-sun-misc-offsets {4}",
                    this.comparedLoadSites,
                    this.compareLoads,
                    this.arrayTypedSites,
                    this.arrayElements,
                    this.sunMiscFilter != null);
        }
        if (this.updaterOffsets != null) {
            diagnose(
                    "Unsafe updater fields: {0} accesses inside the JDK''s updater reach only volatile reference fields"
                            + " (unsafe-updater-fields)",
                    this.updaterFieldSites);
        }
        if (this.referencesLinkageOnly) {
            diagnose(
                    "{0}: {1,number,#} reflective edges into VarHandleReferences access methods activated nothing;"
                            + " {2,number,#} access methods left waiting",
                    CallGraphRun.VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION,
                    this.deadReflectiveEdges,
                    this.waitingAccessMethods());
        }
        this.logStillWaiting();
        if (this.unified != null) {
            this.unified.finish(diagnostics);
        }
        this.generated.clear();
        this.encapsulated.clear();
        this.activeEncapsulated.clear();
        this.reflectivelyReached.clear();
        this.accessibleReceivers.clear();
        this.accessibleArrays.clear();
        this.accessesByBase.clear();
        this.volatileFields.clear();
        this.offsetFields.clear();
        this.elementFields.clear();
        this.passThroughs.clear();
        this.indexes.clear();
        this.unmodelledCallees.clear();
        this.siteModels.clear();
        this.siteArguments.clear();
        this.staticBases.clear();
        this.deferredStaticBases.clear();
        this.bases.clear();
        this.edgeStaticBases.clear();
        this.clazzWatches.clear();
        this.clazzWatchesByVar.clear();
        this.staticReferenceClasses = null;
        this.storedSummaries.clear();
        this.loadedSummaries.clear();
        this.sunMiscStoredSummaries.clear();
        this.sunMiscLoadedSummaries.clear();
    }

    /** Models an access of a handle: exactly when the handle is resolved, else coarsely or by refusing the run. */
    private void handleAccess(
            final Invoke invoke, final InvokeInstanceExp call, final Access access, final JMethod container) {
        final List<Var> arguments = call.getArgs();
        final int coordinates = arguments.size() - access.values;
        if (coordinates < 0) {
            // Fewer arguments than the mode's values: the call throws for every handle, nothing moves.
            return;
        }
        final List<Handle> handles =
                this.resolve(call.getBase(), container, new HashSet<>()).handles();
        if (handles != null && handles.stream().noneMatch(VarHandlePlugin::isNumberField)) {
            this.resolved(invoke, arguments, access, handles, coordinates, container);
            return;
        }
        if (stored(arguments, access).isEmpty() && loaded(invoke, access) == null) {
            this.nameFields(invoke, handles == null ? List.of() : handles, coordinates);
            return;
        }
        // a call that moves an object through the handle of a number: the machine boxes it, and the model stays the one
        // of an unresolved handle
        this.sites.addUnresolved(invoke);
        if (coordinates == 0) {
            throw new IllegalStateException("refused: an unresolved static VarHandle access moves a reference into or"
                    + " out of a field the analysis cannot name, in " + container.getSignature() + " line "
                    + invoke.getLineNumber() + " (" + call.getMethodRef() + ")");
        }
        this.addCoarse(invoke, arguments, access, false);
    }

    private static boolean isNumberField(final Handle handle) {
        return handle instanceof FieldHandle(final JField field) && !(field.getType() instanceof ReferenceType);
    }

    /** Records the fields of a call that moves no object: nothing is modelled, only the result says which they are. */
    private void nameFields(final Invoke invoke, final List<Handle> handles, final int coordinates) {
        for (final Handle handle : handles) {
            if (handle instanceof FieldHandle(final JField field) && handle.coordinates() == coordinates) {
                this.sites.addResolved(invoke, field.toString());
            }
        }
    }

    /**
     * Models an access of resolved handles with the call's number of coordinates. An element access on a variable not
     * declared as an array may receive objects that are no arrays, on which the call throws: it reaches the elements of
     * the arrays among its objects, through the coarse model limited to elements.
     */
    private void resolved(
            final Invoke invoke,
            final List<Var> arguments,
            final Access access,
            final List<Handle> handles,
            final int coordinates,
            final JMethod container) {
        final List<Stmt> statements = new ArrayList<>();
        for (final Handle handle : handles) {
            if (handle.coordinates() != coordinates) {
                continue;
            }
            this.sites.addResolved(invoke, handle instanceof FieldHandle(final JField field) ? field.toString() : "[]");
            if (handle instanceof ElementHandle element && !(arguments.get(0).getType() instanceof ArrayType)) {
                if (element.reference()) {
                    this.addCoarse(invoke, arguments, access, true);
                }
            } else {
                exact(handle, arguments, access, invoke.getResult(), statements);
            }
        }
        if (!statements.isEmpty()) {
            this.generated.computeIfAbsent(container, key -> new ArrayList<>()).addAll(statements);
        }
    }

    /**
     * Adds the loads and stores of a resolved handle's access; a primitive field or element moves no object. The stored
     * value is the last argument, read only for a storing access: a load of a static field has no argument at all.
     */
    private static void exact(
            final Handle handle,
            final List<Var> arguments,
            final Access access,
            final @Nullable Var result,
            final List<Stmt> statements) {
        final Var loaded = access.loads ? result : null;
        switch (handle) {
            case FieldHandle(final JField field) -> {
                if (!(field.getType() instanceof ReferenceType)) {
                    return;
                }
                if (access.stores) {
                    statements.add(new StoreField(fieldAccess(field, arguments), storedValue(arguments)));
                }
                if (loaded != null) {
                    statements.add(new LoadField(loaded, fieldAccess(field, arguments)));
                }
            }
            case ElementHandle(final boolean reference) -> {
                if (!reference) {
                    return;
                }
                if (access.stores) {
                    statements.add(new StoreArray(
                            new ArrayAccess(arguments.get(0), arguments.get(1)), storedValue(arguments)));
                }
                if (loaded != null) {
                    statements.add(new LoadArray(loaded, new ArrayAccess(arguments.get(0), arguments.get(1))));
                }
            }
            default -> throw new IllegalStateException("a VarHandle of unknown kind: " + handle);
        }
    }

    /** The value a storing access stores: its last argument (a storing mode has at least one value argument). */
    private static Var storedValue(final List<Var> arguments) {
        return arguments.get(arguments.size() - 1);
    }

    private static FieldAccess fieldAccess(final JField field, final List<Var> arguments) {
        return field.isStatic()
                ? new StaticFieldAccess(field.getRef())
                : new InstanceFieldAccess(field.getRef(), arguments.get(0));
    }

    /**
     * Registers the coarse model of an access at its first argument, when it moves a reference; the registered model,
     * or null.
     */
    private @Nullable Coarse addCoarse(
            final Invoke invoke, final List<Var> arguments, final Access access, final boolean elementsOnly) {
        if (arguments.isEmpty()) {
            return null;
        }
        final List<Var> stored = stored(arguments, access);
        final Var loaded = loaded(invoke, access);
        if (stored.isEmpty() && loaded == null) {
            return null;
        }
        final Coarse added = new Coarse(invoke, stored, loaded, elementsOnly);
        this.accessesOf(arguments.get(0)).coarse.add(added);
        return added;
    }

    private Accesses accessesOf(final Var base) {
        return this.accessesByBase.computeIfAbsent(base, key -> new Accesses());
    }

    /**
     * Adds where the values of an offset variable of a method come from, through copies, casts, arithmetic, static
     * final fields and the offset methods of {@code Unsafe}. A variable seen again on the way adds nothing, as its
     * sources are added already; a parameter (its value on entry) or a variable without a definition is of unknown
     * source. A parameter's definitions are still traced, as the method may assign it a field offset. A trace past
     * {@link #MAX_TRACE_STEPS} is of unknown source and marked exhausted.
     */
    private void traceOffset(
            final Var variable, final JMethod method, final Set<Var> visiting, final OffsetSources into) {
        if (!visiting.add(variable)) {
            return;
        }
        if (this.isTraceExhausted()) {
            into.unknown = true;
            into.exhausted = true;
            return;
        }
        final List<DefinitionStmt<?, ?>> definitions = this.index(method).definitions(variable);
        if (definitions.isEmpty() || isParameter(variable, method)) {
            into.unknown = true;
        }
        for (final DefinitionStmt<?, ?> definition : definitions) {
            switch (definition) {
                case Copy copy -> this.traceOffset(copy.getRValue(), method, visiting, into);
                case Cast cast -> this.traceOffset(cast.getRValue().getValue(), method, visiting, into);
                case Binary binary -> this.traceArithmetic(binary.getRValue(), method, visiting, into);
                case LoadField load when load.isStatic() -> into.add(this.offsetField(load));
                case Invoke call -> offsetCall(call, method, into);
                default -> into.unknown = true;
            }
        }
    }

    /**
     * Counts one step of the offset traces of the current access and returns whether they passed
     * {@link #MAX_TRACE_STEPS}: a source trace then answers an exhausted unknown source (never precise, never free of
     * field sources), and an element trace no element offset, which keeps the access coarse. A static final field
     * whose trace passed the bound is not cached, so a later access traces it again with its own steps. Once
     * exhausted, every element trace step answers no, so a yes rests only on variables traced in full before it.
     */
    private boolean isTraceExhausted() {
        this.traceSteps++;
        return this.traceSteps > MAX_TRACE_STEPS;
    }

    /** The definitions and uses of the variables of a method, built once per method. */
    private MethodIndex index(final JMethod method) {
        return this.indexes.computeIfAbsent(method, key -> new MethodIndex(key.getIR()));
    }

    /** Adds the sources of both operands of offset arithmetic; any other binary expression is of unknown source. */
    private void traceArithmetic(
            final BinaryExp expression, final JMethod method, final Set<Var> visiting, final OffsetSources into) {
        if (!isOffsetArithmetic(expression)) {
            into.unknown = true;
            return;
        }
        into.combined = true;
        this.traceOffset(expression.getOperand1(), method, visiting, into);
        this.traceOffset(expression.getOperand2(), method, visiting, into);
    }

    /** Whether arithmetic with one operand derived from {@code arrayBaseOffset} is so derived; any other is not. */
    private Derived arithmeticDerived(final BinaryExp expression, final JMethod method, final DerivedTrace trace) {
        if (!isOffsetArithmetic(expression)) {
            return Derived.NO;
        }
        return this.elementDerived(expression.getOperand1(), method, trace) == Derived.YES
                        || this.elementDerived(expression.getOperand2(), method, trace) == Derived.YES
                ? Derived.YES
                : Derived.NO;
    }

    private static boolean isOffsetArithmetic(final BinaryExp expression) {
        return expression instanceof ArithmeticExp
                || expression instanceof ShiftExp
                || expression instanceof BitwiseExp;
    }

    /**
     * Whether an offset variable of a method is derived from {@code arrayBaseOffset} by each of its definitions: a copy
     * or cast of such a value, arithmetic with such a value as one operand (the other, such as the scaled index, may be
     * anything), a static final field every store of which is such a value ({@link #elementField}), or the call itself.
     * Any other definition (a literal, another call or load) and a parameter (its value on entry, even when the
     * method also assigns it) make the variable no element offset, as it may hold a field offset. Together with no
     * field offset among its sources this is an element offset.
     *
     * <p>A variable met again while it is open on the current path of definitions is a cycle, which adds no value of
     * its own: it is neutral for the definitions of the variable it returns to, and leaves the variables between
     * undecided for any other trace ({@link DerivedTrace}). A variable met again on another path is traced again.
     */
    private Derived elementDerived(final Var variable, final JMethod method, final DerivedTrace trace) {
        final Derived known = trace.decided.get(variable);
        if (known != null) {
            return known;
        }
        final Integer open = trace.path.get(variable);
        if (open != null) {
            trace.shallowest = Math.min(trace.shallowest, open);
            return Derived.CYCLE;
        }
        if (this.isTraceExhausted()) {
            return Derived.NO;
        }
        final int depth = trace.path.size();
        trace.path.put(variable, depth);
        final int outer = trace.shallowest;
        trace.shallowest = Integer.MAX_VALUE;
        try {
            final Derived result = this.definitionsDerived(variable, method, trace);
            if (trace.shallowest < depth && result != Derived.NO) {
                // Decided only for the trace of a variable still open above: not kept.
                return result;
            }
            // Only cycles back to the variable itself: no value from anywhere else, no element offset.
            final Derived decided = result == Derived.YES ? Derived.YES : Derived.NO;
            trace.decided.put(variable, decided);
            return decided;
        } finally {
            trace.path.remove(variable);
            trace.shallowest = Math.min(outer, trace.shallowest);
        }
    }

    /** Whether each definition of an open variable is derived from {@code arrayBaseOffset}, for {@link #elementDerived}. */
    private Derived definitionsDerived(final Var variable, final JMethod method, final DerivedTrace trace) {
        if (isParameter(variable, method)) {
            // Its value on entry may be a field offset.
            return Derived.NO;
        }
        final List<DefinitionStmt<?, ?>> definitions = this.index(method).definitions(variable);
        if (definitions.isEmpty()) {
            // No definition the trace sees: its value may be a field offset.
            return Derived.NO;
        }
        boolean derived = false;
        for (final DefinitionStmt<?, ?> definition : definitions) {
            final Derived one = switch (definition) {
                case Copy copy -> this.elementDerived(copy.getRValue(), method, trace);
                case Cast cast -> this.elementDerived(cast.getRValue().getValue(), method, trace);
                case Binary binary -> this.arithmeticDerived(binary.getRValue(), method, trace);
                case LoadField load when load.isStatic() -> this.elementField(load);
                case Invoke call -> isArrayBaseOffset(call) ? Derived.YES : Derived.NO;
                default -> Derived.NO;
            };
            if (one == Derived.NO) {
                return Derived.NO;
            }
            derived |= one == Derived.YES;
        }
        return derived ? Derived.YES : Derived.CYCLE;
    }

    /**
     * Whether every store into a static final field (in its own class) is derived from {@code arrayBaseOffset}; a field
     * that is not static final or has no store is not, and one met again while it is traced is a cycle, neutral for
     * the field it returns to. A field decided while it depends on a field still open above it is not cached
     * ({@link FieldTrace}): it is traced again when it is met outside that field's trace.
     */
    private Derived elementField(final LoadField load) {
        final JField field = load.getFieldRef().resolveNullable();
        if (field == null || !field.isFinal()) {
            return Derived.NO;
        }
        final Derived known = this.elementFields.get(field);
        if (known != null) {
            return known;
        }
        final FieldTrace trace = this.elementFieldTrace;
        if (trace.metAgain(field)) {
            return Derived.CYCLE;
        }
        final int depth = trace.open(field);
        final int outer = trace.begin();
        try {
            final Derived result = this.storesDerived(field);
            if (this.traceSteps > MAX_TRACE_STEPS) {
                // The bound cut the trace short: no, and not cached, as a later access traces it with its own steps.
                return Derived.NO;
            }
            if (trace.isFinal(depth) || result == Derived.NO) {
                // An undecided field (only cycles back to itself) is no element offset.
                final Derived decided = result == Derived.YES ? Derived.YES : Derived.NO;
                this.elementFields.put(field, decided);
                return decided;
            }
            return result;
        } finally {
            trace.close(field, outer);
        }
    }

    /** Whether every store into an open static final field is derived from {@code arrayBaseOffset}. */
    private Derived storesDerived(final JField field) {
        boolean derived = false;
        boolean stored = false;
        for (final JMethod method : field.getDeclaringClass().getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof StoreField store && storesInto(store, field)) {
                    stored = true;
                    final Derived one = this.elementDerived(store.getRValue(), method, new DerivedTrace());
                    if (one == Derived.NO) {
                        return Derived.NO;
                    }
                    derived |= one == Derived.YES;
                }
            }
        }
        if (!stored) {
            return Derived.NO;
        }
        return derived ? Derived.YES : Derived.CYCLE;
    }

    private static boolean isArrayBaseOffset(final Invoke invoke) {
        return invoke.getInvokeExp() instanceof InvokeInstanceExp call
                && isUnsafeClassName(call.getMethodRef().getDeclaringClass().getName())
                && call.getMethodRef().getName().equals(ARRAY_BASE_OFFSET);
    }

    /**
     * Where the values of a static final field come from: every store into it in its own class (only its class's
     * initializer may store into it). A field that is not static final, has no store, or is met again while it is
     * traced (a cycle) is of unknown source. A field traced while it depends on a field still open above it is not
     * cached ({@link FieldTrace}): it holds that field's unknown source only for that field's trace.
     */
    private OffsetSources offsetField(final LoadField load) {
        final JField field = load.getFieldRef().resolveNullable();
        if (field == null || !field.isFinal()) {
            return OffsetSources.unknown();
        }
        final OffsetSources known = this.offsetFields.get(field);
        if (known != null) {
            return known;
        }
        final FieldTrace trace = this.offsetFieldTrace;
        if (trace.metAgain(field)) {
            return OffsetSources.unknown();
        }
        final int depth = trace.open(field);
        final int outer = trace.begin();
        try {
            final OffsetSources result = this.storesSources(field);
            if (trace.isFinal(depth) && !result.exhausted) {
                this.offsetFields.put(field, result);
            }
            return result;
        } finally {
            trace.close(field, outer);
        }
    }

    /** The sources of every store into an open static final field; unknown when it has no store. */
    private OffsetSources storesSources(final JField field) {
        final OffsetSources sources = new OffsetSources();
        boolean stored = false;
        for (final JMethod method : field.getDeclaringClass().getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof StoreField store && storesInto(store, field)) {
                    stored = true;
                    this.traceOffset(store.getRValue(), method, new HashSet<>(), sources);
                }
            }
        }
        return stored ? sources : OffsetSources.unknown();
    }

    /** Whether a variable is a parameter of a method (or its receiver), whose value on entry no definition gives. */
    private static boolean isParameter(final Var variable, final JMethod method) {
        final IR ir = method.getIR();
        return ir.getParams().contains(variable) || variable.equals(ir.getThis());
    }

    /**
     * Whether a loaded reference can reach nothing (option {@code unsafe-compare-loads}): every use of the variable in
     * the method is an operand of a reference comparison ({@code ==}, {@code !=}, a null test), or it has no use. Such a
     * load moves no object anywhere, so leaving it out loses no flow.
     */
    private static boolean isOnlyCompared(final @Nullable Var loaded, final JMethod method) {
        if (loaded == null || isParameter(loaded, method)) {
            return false;
        }
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (!stmt.getUses().contains(loaded)) {
                continue;
            }
            if (!(stmt instanceof If test)
                    || !(test.getCondition().getOperator() == ConditionExp.Op.EQ
                            || test.getCondition().getOperator() == ConditionExp.Op.NE)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the bytecode types a variable as an array of references, which the verifier then guarantees for every
     * object it holds (option {@code unsafe-array-elements}): a parameter declared so by the method's descriptor, or a
     * variable every definition of which is a new array, a cast, a field load or a call result of such a type, or a copy
     * of such a variable. An array has no reference slot but its elements, and under the contract of {@code Unsafe} an
     * offset defined on an array is an element offset, so an access on such an object reaches only its elements. Keyed
     * on these declared types, not on the variable's inferred type or its objects.
     */
    private static boolean isReferenceArray(final Var variable, final JMethod method, final Set<Var> visiting) {
        final IR ir = method.getIR();
        final int parameter = ir.getParams().indexOf(variable);
        if (parameter >= 0 && !isReferenceArrayType(method.getParamType(parameter))) {
            return false;
        }
        if (variable.equals(ir.getThis()) || !visiting.add(variable)) {
            return false;
        }
        // A parameter is defined on entry by its declared type; any assignment in the method must be typed too.
        boolean defined = parameter >= 0;
        for (final Stmt stmt : ir.getStmts()) {
            if (!(stmt instanceof DefinitionStmt<?, ?> definition) || !variable.equals(definition.getLValue())) {
                continue;
            }
            defined = true;
            if (!isReferenceArrayDefinition(stmt, method, visiting)) {
                return false;
            }
        }
        return defined;
    }

    /** Whether a definition gives its variable an array of references as its declared type ({@link #isReferenceArray}). */
    private static boolean isReferenceArrayDefinition(final Stmt stmt, final JMethod method, final Set<Var> visiting) {
        return switch (stmt) {
            case Cast cast -> isReferenceArrayType(cast.getRValue().getCastType());
            case New allocation -> isReferenceArrayType(allocation.getRValue().getType());
            case LoadField load -> isReferenceArrayType(load.getFieldRef().getType());
            case Invoke call -> isReferenceArrayType(call.getMethodRef().getReturnType());
            case Copy copy -> isReferenceArray(copy.getRValue(), method, visiting);
            default -> false;
        };
    }

    private static boolean isReferenceArrayType(final Type type) {
        return type instanceof ArrayType array && array.elementType() instanceof ReferenceType;
    }

    /**
     * Adds the source of an offset that is the result of a call: {@code objectFieldOffset} of a field the analysis
     * names, {@code arrayBaseOffset}, an offset of another field ({@code objectFieldOffset} of an unnamed field,
     * {@code staticFieldOffset}), or of unknown source for any other call.
     */
    private static void offsetCall(final Invoke invoke, final JMethod method, final OffsetSources into) {
        if (!(invoke.getInvokeExp() instanceof InvokeInstanceExp call)
                || !isUnsafeClassName(call.getMethodRef().getDeclaringClass().getName())) {
            into.unknown = true;
            return;
        }
        switch (call.getMethodRef().getName()) {
            case OBJECT_FIELD_OFFSET -> {
                final List<JField> named = offsetFields(call.getArgs(), method);
                if (named == null) {
                    into.otherField = true;
                } else {
                    into.fields.addAll(named);
                }
            }
            case ARRAY_BASE_OFFSET -> into.elementBase = true;
            case STATIC_FIELD_OFFSET -> into.otherField = true;
            default -> into.unknown = true;
        }
    }

    /**
     * The fields an {@code objectFieldOffset} call names: of {@code (Class, String)} with constants, the field of that
     * name among the class's own fields (the JVM looks up no other); of {@code (Field)}, the fields every definition
     * of the argument names ({@link #namedFields}). Null when a field is not named.
     */
    private static @Nullable List<JField> offsetFields(final List<Var> arguments, final JMethod method) {
        if (arguments.size() == 2) {
            final JClass owner = classConstant(arguments.get(0)) instanceof ClassType type ? type.getJClass() : null;
            final String name = stringConstant(arguments.get(1));
            final JField field = owner == null || name == null ? null : unambiguousDeclaredField(owner, name);
            return field == null ? null : List.of(field);
        }
        return arguments.size() == 1 ? namedFields(arguments.get(0), method, new HashSet<>()) : null;
    }

    /**
     * The fields a {@code Field} variable of a method may hold: every definition must be, through copies and casts,
     * {@code Class#getDeclaredField} or {@code Class#getField} of a constant class and a constant name, and find a
     * field; null otherwise, as for a parameter. A variable seen again on the way adds no field.
     */
    private static @Nullable List<JField> namedFields(
            final Var variable, final JMethod method, final Set<Var> visiting) {
        if (isParameter(variable, method)) {
            // Its value on entry is no definition: it may hold any field, even when the method assigns it.
            return null;
        }
        if (!visiting.add(variable)) {
            return List.of();
        }
        final List<JField> named = new ArrayList<>();
        boolean defined = false;
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                defined = true;
                final List<JField> found = switch (definition) {
                    case Copy copy -> namedFields(copy.getRValue(), method, visiting);
                    case Cast cast -> namedFields(cast.getRValue().getValue(), method, visiting);
                    case Invoke lookup -> namedField(lookup);
                    default -> null;
                };
                if (found == null) {
                    return null;
                }
                named.addAll(found);
            }
        }
        return defined ? List.copyOf(named) : null;
    }

    /**
     * The field a call of {@code Class#getDeclaredField} (declared in the class) or {@code Class#getField} (the public
     * field the JVM finds) of a constant class and a constant name finds; null for any other call or no such field.
     */
    private static @Nullable List<JField> namedField(final Invoke lookup) {
        if (!(lookup.getInvokeExp() instanceof InvokeInstanceExp call)
                || !call.getMethodRef().getDeclaringClass().getName().equals(CLASS)
                || call.getArgs().size() != 1
                || !(classConstant(call.getBase()) instanceof ClassType type)) {
            return null;
        }
        final JClass owner = type.getJClass();
        final String name = stringConstant(call.getArgs().get(0));
        if (owner == null || name == null) {
            return null;
        }
        final JField field;
        try {
            field = switch (call.getMethodRef().getName()) {
                case GET_DECLARED_FIELD -> owner.getDeclaredField(name);
                case GET_FIELD -> publicField(owner, name);
                default -> null;
            };
        } catch (final AmbiguousMemberException ambiguous) {
            // Several fields of that name (legal in a class file): the field is not named, the access stays coarse.
            return null;
        }
        return field == null ? null : List.of(field);
    }

    /**
     * The field of a name among a class's own fields, or null when there is none or several (legal in a class file,
     * where the JVM's choice is not the analysis's to guess).
     */
    private static @Nullable JField unambiguousDeclaredField(final JClass owner, final String name) {
        try {
            return owner.getDeclaredField(name);
        } catch (final AmbiguousMemberException ambiguous) {
            return null;
        }
    }

    /** The reference value an access stores: its last argument, when the mode stores and it is a reference. */
    private static List<Var> stored(final List<Var> arguments, final Access access) {
        if (!access.stores || arguments.isEmpty()) {
            return List.of();
        }
        final Var value = arguments.get(arguments.size() - 1);
        return value.getType() instanceof ReferenceType ? List.of(value) : List.of();
    }

    /** The reference variable an access loads into, or null. */
    private static @Nullable Var loaded(final Invoke invoke, final Access access) {
        final Var result = invoke.getResult();
        return access.loads && result != null && result.getType() instanceof ReferenceType ? result : null;
    }

    /**
     * The reference fields of an object that is no static field base (with the inherited ones), or the elements of a
     * reference array ({@link #reachesElements}).
     */
    private List<Pointer> contents(final CSObj object, final CSManager manager) {
        final Type type = object.getObject().getType();
        if (type instanceof ArrayType array) {
            return array.elementType() instanceof ReferenceType && this.reachesElements(object)
                    ? List.of(manager.getArrayIndex(object))
                    : List.of();
        }
        if (!(type instanceof ClassType classType)) {
            return List.of();
        }
        final List<Pointer> pointers = new ArrayList<>();
        for (final JField field :
                this.referenceFields.computeIfAbsent(classType.getJClass(), VarHandlePlugin::fields)) {
            pointers.add(manager.getInstanceField(object, field));
        }
        return pointers;
    }

    /**
     * Whether a coarse access reaches the elements of an array: with option {@code unsafe-skip-nonfunctional-arrays}
     * only when the analysis models the array as functional, as the solver's array store and load rules and its
     * reflective {@code Array.set} and {@code Array.get} do. The non-functional arrays are Tai-e's merged zero-length
     * arrays (one per type), on which every element access throws on the JVM, and any other array mock it makes
     * non-functional. Without the option every array.
     */
    private boolean reachesElements(final CSObj array) {
        return !this.skipNonFunctionalArrays || array.getObject().isFunctional();
    }

    /**
     * The reference static fields the classes of a static field base declare; refuses the run when the analysis cannot
     * name the classes, as the access then moves a reference into or out of an unknown static field.
     */
    private List<Pointer> staticContents(final StaticBase base, final CSManager manager) {
        final FieldOwners open = base.open();
        final Collection<JClass> owners = open != null && open.unresolved == null ? open.owners : base.owners();
        if (owners == null) {
            throw refusedUnnamedBase(base);
        }
        final List<Pointer> pointers = new ArrayList<>();
        for (final JClass owner : owners) {
            for (final JField field :
                    this.staticReferenceFields.computeIfAbsent(owner, VarHandlePlugin::staticFields)) {
                pointers.add(manager.getStaticField(field));
            }
        }
        if (open != null && open.everyClass) {
            pointers.add(outsideStatics(CallGraphDump.require(this.solver), manager));
        }
        return pointers;
    }

    /** The refusal of an access through a static field base whose classes the analysis cannot name. */
    private static IllegalStateException refusedUnnamedBase(final StaticBase base) {
        final FieldOwners open = base.open();
        return new IllegalStateException("refused: an Unsafe access moves a reference into or out of a static field"
                + " base of a class the analysis cannot name, from "
                + base.site().getContainer().getSignature()
                + " line " + base.site().getLineNumber() + " ("
                + base.site().getMethodRef() + ")"
                + (open != null ? "; a Field object it may stand for names no member: " + open.unresolved : ""));
    }

    private static List<JField> staticFields(final JClass type) {
        final List<JField> result = new ArrayList<>();
        for (final JField field : type.getDeclaredFields()) {
            if (field.isStatic() && field.getType() instanceof ReferenceType) {
                result.add(field);
            }
        }
        return List.copyOf(result);
    }

    private static List<JField> fields(final JClass type) {
        final List<JField> result = new ArrayList<>();
        for (JClass current = type; current != null; current = current.getSuperClass()) {
            for (final JField field : current.getDeclaredFields()) {
                if (!field.isStatic() && field.getType() instanceof ReferenceType) {
                    result.add(field);
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * Resolves the handles a variable of a method may hold: every definition must resolve. A variable seen again on
     * the way (a cycle of copies) adds no handle; a parameter is not resolved, even when the method assigns it.
     */
    private Resolution resolve(final Var variable, final JMethod method, final Set<Var> visiting) {
        if (isParameter(variable, method)) {
            // Its value on entry is no definition the trace sees: it may hold any handle.
            return UNRESOLVED;
        }
        if (!visiting.add(variable)) {
            return new Resolution(List.of());
        }
        final List<Handle> handles = new ArrayList<>();
        boolean defined = false;
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                defined = true;
                final List<Handle> found =
                        this.definition(definition, method, visiting).handles();
                if (found == null) {
                    return UNRESOLVED;
                }
                handles.addAll(found);
            }
        }
        return defined ? new Resolution(List.copyOf(handles)) : UNRESOLVED;
    }

    private Resolution definition(
            final DefinitionStmt<?, ?> definition, final JMethod method, final Set<Var> visiting) {
        return switch (definition) {
            case Copy copy -> this.resolve(copy.getRValue(), method, visiting);
            case Cast cast -> this.resolve(cast.getRValue().getValue(), method, visiting);
            case LoadField load when load.isStatic() -> this.staticField(load);
            case Invoke factory -> factory(factory, method);
            default -> UNRESOLVED;
        };
    }

    /**
     * Resolves a static final field of handles: only its own class may store into it, so every store there must
     * resolve. A field met again while it is being resolved (a cycle) is not resolved.
     */
    private Resolution staticField(final LoadField load) {
        final JField field = load.getFieldRef().resolveNullable();
        if (field == null || !field.isFinal()) {
            return UNRESOLVED;
        }
        final Resolution known = this.fields.get(field);
        if (known != null) {
            return known;
        }
        this.fields.put(field, UNRESOLVED);
        final Resolution resolution = this.stores(field);
        this.fields.put(field, resolution);
        return resolution;
    }

    /** Resolves every store into a static field in its own class: unresolved when one does not resolve or none exists. */
    private Resolution stores(final JField field) {
        final List<Handle> handles = new ArrayList<>();
        boolean stored = false;
        for (final JMethod method : field.getDeclaringClass().getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof StoreField store && storesInto(store, field)) {
                    stored = true;
                    final List<Handle> found = this.resolve(store.getRValue(), method, new HashSet<>())
                            .handles();
                    if (found == null) {
                        return UNRESOLVED;
                    }
                    handles.addAll(found);
                }
            }
        }
        return stored ? new Resolution(List.copyOf(handles)) : UNRESOLVED;
    }

    private static boolean storesInto(final StoreField store, final JField field) {
        return store.isStatic() && field.equals(store.getFieldRef().resolveNullable());
    }

    /** Resolves a handle factory call with constant arguments. */
    private static Resolution factory(final Invoke invoke, final JMethod method) {
        final InvokeExp call = invoke.getInvokeExp();
        final MethodRef factory = call.getMethodRef();
        final String owner = factory.getDeclaringClass().getName();
        final String name = factory.getName();
        final List<Var> arguments = call.getArgs();
        final Handle handle;
        if (owner.equals(LOOKUP)) {
            handle = lookupFactory(name, arguments, method);
        } else if (owner.equals(METHOD_HANDLES)) {
            handle = arrayFactory(name, arguments);
        } else if (owner.equals(MH_UTIL)) {
            handle = mhUtilFactory(name, arguments, method);
        } else {
            handle = null;
        }
        return handle == null ? UNRESOLVED : new Resolution(List.of(handle));
    }

    /** {@code MethodHandles.Lookup#findVarHandle} and {@code #findStaticVarHandle}: (class, name, type). */
    private static @Nullable Handle lookupFactory(final String name, final List<Var> arguments, final JMethod method) {
        if (arguments.size() != 3 || !(name.equals(FIND_FIELD) || name.equals(FIND_STATIC_FIELD))) {
            return null;
        }
        return field(
                classConstant(arguments.get(0)),
                stringConstant(arguments.get(1)),
                fieldType(arguments.get(2), method),
                name.equals(FIND_STATIC_FIELD));
    }

    /** {@code MethodHandles#arrayElementVarHandle}: (array class). */
    private static @Nullable Handle arrayFactory(final String name, final List<Var> arguments) {
        if (!name.equals(ARRAY_ELEMENT) || arguments.size() != 1) {
            return null;
        }
        return classConstant(arguments.get(0)) instanceof ArrayType array
                ? new ElementHandle(array.elementType() instanceof ReferenceType)
                : null;
    }

    /** {@code jdk.internal.invoke.MhUtil#findVarHandle}: (lookup, class, name, type) or (lookup, name, type). */
    private static @Nullable Handle mhUtilFactory(final String name, final List<Var> arguments, final JMethod method) {
        if (!name.equals(FIND_FIELD)) {
            return null;
        }
        if (arguments.size() == 4) {
            return field(
                    classConstant(arguments.get(1)),
                    stringConstant(arguments.get(2)),
                    fieldType(arguments.get(3), method),
                    false);
        }
        if (arguments.size() == 3) {
            return field(
                    lookupClass(arguments.get(0), method),
                    stringConstant(arguments.get(1)),
                    fieldType(arguments.get(2), method),
                    false);
        }
        return null;
    }

    /**
     * The field a factory finds: the field of that name and type the JVM resolves from the class (JVMS 5.4.3.2: the
     * class's own fields, then its superinterfaces and theirs, then its superclass the same way); null when it has
     * another staticness (the factory throws), when none is found, when the walk meets a phantom class or interface
     * (its fields and supertypes are unknown), or when several superinterfaces of one class declare such a field
     * (resolution then depends on the order of the interfaces, which the analysis does not rely on).
     */
    private static @Nullable Handle field(
            final @Nullable Type owner,
            final @Nullable String name,
            final @Nullable Type type,
            final boolean isStatic) {
        if (!(owner instanceof ClassType classType) || name == null || type == null) {
            return null;
        }
        for (JClass current = classType.getJClass(); current != null; current = current.getSuperClass()) {
            final Set<JField> found = new HashSet<>();
            if (!classFields(current, name, type, found)) {
                return null;
            }
            if (!found.isEmpty()) {
                final JField field = found.iterator().next();
                return found.size() == 1 && field.isStatic() == isStatic ? new FieldHandle(field) : null;
            }
        }
        return null;
    }

    /**
     * Adds the field of that name and type a class declares, else the ones its superinterfaces resolve to; false when
     * the class or an interface on the way is phantom, whose fields and supertypes are unknown.
     */
    private static boolean classFields(
            final JClass type, final String name, final Type fieldType, final Set<JField> found) {
        if (type.isPhantom()) {
            return false;
        }
        final JField own = type.getDeclaredField(name, fieldType);
        if (own != null) {
            found.add(own);
            return true;
        }
        for (final JClass implemented : type.getInterfaces()) {
            if (!interfaceFields(implemented, name, fieldType, found, new HashSet<>())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Adds the field of that name and type an interface declares, else the ones its superinterfaces resolve to (the
     * order of JVM field resolution within one superinterface); false when a phantom interface is met on the way,
     * whose fields and superinterfaces are unknown.
     */
    private static boolean interfaceFields(
            final JClass type,
            final String name,
            final Type fieldType,
            final Set<JField> found,
            final Set<JClass> seen) {
        if (!seen.add(type)) {
            return true;
        }
        if (type.isPhantom()) {
            return false;
        }
        final JField own = type.getDeclaredField(name, fieldType);
        if (own != null) {
            found.add(own);
            return true;
        }
        for (final JClass implemented : type.getInterfaces()) {
            if (!interfaceFields(implemented, name, fieldType, found, seen)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The class of a lookup that is the result of {@code MethodHandles#lookup()} in the method itself, else null (a
     * parameter is a lookup of any class, even when the method assigns it).
     */
    private static @Nullable Type lookupClass(final Var lookup, final JMethod method) {
        if (isParameter(lookup, method)) {
            return null;
        }
        boolean defined = false;
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && lookup.equals(definition.getLValue())) {
                if (!isLookupFactory(definition)) {
                    return null;
                }
                defined = true;
            }
        }
        return defined ? method.getDeclaringClass().getType() : null;
    }

    /** Whether a definition is a call of {@code MethodHandles#lookup()}. */
    private static boolean isLookupFactory(final DefinitionStmt<?, ?> definition) {
        return definition instanceof Invoke invoke
                && invoke.getInvokeExp() instanceof InvokeStatic call
                && call.getMethodRef().getDeclaringClass().getName().equals(METHOD_HANDLES)
                && call.getMethodRef().getName().equals(LOOKUP_FACTORY)
                && call.getArgs().isEmpty();
    }

    private static @Nullable Type classConstant(final Var variable) {
        return variable.isConst() && variable.getConstValue() instanceof ClassLiteral literal
                ? literal.getTypeValue()
                : null;
    }

    /** The type a class object names: a class constant, or what {@code int.class} is compiled to, a read of {@code Integer.TYPE}, as the only definition. */
    private static @Nullable Type fieldType(final Var variable, final JMethod method) {
        final Type constant = classConstant(variable);
        if (constant != null || isParameter(variable, method)) {
            return constant;
        }
        Type found = null;
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                final Type type = definition instanceof LoadField load ? numberType(load) : null;
                if (type == null || found != null) {
                    return null;
                }
                found = type;
            }
        }
        return found;
    }

    /** The type whose class object the static field {@code TYPE} of a box class holds, null for any other field. */
    private static @Nullable Type numberType(final LoadField load) {
        if (!load.isStatic() || !load.getFieldRef().getName().equals("TYPE")) {
            return null;
        }
        return switch (load.getFieldRef().getDeclaringClass().getName()) {
            case "java.lang.Integer" -> pascal.taie.language.type.IntType.INT;
            case "java.lang.Long" -> pascal.taie.language.type.LongType.LONG;
            case "java.lang.Boolean" -> pascal.taie.language.type.BooleanType.BOOLEAN;
            case "java.lang.Byte" -> pascal.taie.language.type.ByteType.BYTE;
            case "java.lang.Short" -> pascal.taie.language.type.ShortType.SHORT;
            case "java.lang.Character" -> pascal.taie.language.type.CharType.CHAR;
            case "java.lang.Float" -> pascal.taie.language.type.FloatType.FLOAT;
            case "java.lang.Double" -> pascal.taie.language.type.DoubleType.DOUBLE;
            default -> null;
        };
    }

    private static @Nullable String stringConstant(final Var variable) {
        return variable.isConst() && variable.getConstValue() instanceof StringLiteral literal
                ? literal.getString()
                : null;
    }

    /**
     * The access of an {@code Unsafe} reference method taking the object and the offset before its values, by its
     * name; null for any other method.
     */
    static @Nullable Access unsafeAccess(final MethodRef method) {
        final String name = method.getName();
        final List<Type> parameters = method.getParameterTypes();
        if (!(name.contains("Reference") || name.contains("Object")) || !takesObjectAndOffset(parameters)) {
            return null;
        }
        final Access access = unsafeKind(name);
        return access != null && parameters.size() == 2 + access.values ? access : null;
    }

    /** Whether an {@code Unsafe} method's first parameters are the object ({@code Object}) and the offset. */
    private static boolean takesObjectAndOffset(final List<Type> parameters) {
        return parameters.size() >= 2
                && parameters.get(0) instanceof ClassType object
                && object.getName().equals(Object.class.getName())
                && parameters.get(1).getName().equals(long.class.getName());
    }

    /** The access of an {@code Unsafe} reference method by its name, or null. */
    private static @Nullable Access unsafeKind(final String name) {
        if (name.startsWith("getAndSet")) {
            return Access.GET_AND_UPDATE;
        }
        if (name.startsWith("compareAndExchange")) {
            return Access.COMPARE_AND_EXCHANGE;
        }
        if (name.startsWith("compareAndSet")
                || name.startsWith("weakCompareAndSet")
                || name.startsWith("compareAndSwap")) {
            return Access.COMPARE_AND_SET;
        }
        if (name.startsWith("put")) {
            return Access.STORE;
        }
        if (name.startsWith("get")) {
            return Access.LOAD;
        }
        return null;
    }

    /** The access of every handle access method, by the name of its mode. */
    private static Map<String, Access> modes() {
        final Map<String, Access> modes = new HashMap<>();
        for (final VarHandle.AccessMode mode : VarHandle.AccessMode.values()) {
            modes.put(mode.methodName(), access(mode.name()));
        }
        return Map.copyOf(modes);
    }

    private static Access access(final String mode) {
        if (mode.startsWith("GET_AND_")) {
            return Access.GET_AND_UPDATE;
        }
        if (mode.startsWith("COMPARE_AND_EXCHANGE")) {
            return Access.COMPARE_AND_EXCHANGE;
        }
        if (mode.contains("COMPARE_AND_SET")) {
            return Access.COMPARE_AND_SET;
        }
        if (mode.startsWith("SET")) {
            return Access.STORE;
        }
        if (mode.startsWith("GET")) {
            return Access.LOAD;
        }
        throw new IllegalStateException("a VarHandle access mode of unknown kind: " + mode);
    }
}
