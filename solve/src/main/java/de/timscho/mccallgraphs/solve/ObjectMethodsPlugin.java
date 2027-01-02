package de.timscho.mccallgraphs.solve;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.TypeDescriptor;
import java.lang.runtime.ObjectMethods;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.exp.CastExp;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.InvokeExp;
import pascal.taie.ir.exp.InvokeInterface;
import pascal.taie.ir.exp.InvokeSpecial;
import pascal.taie.ir.exp.InvokeStatic;
import pascal.taie.ir.exp.InvokeVirtual;
import pascal.taie.ir.exp.Literal;
import pascal.taie.ir.exp.MethodHandle;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Subsignature;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.PrimitiveType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;
import pascal.taie.language.type.VoidType;

/**
 * Analysis plugin for the invokedynamic sites of records' {@code toString}, {@code hashCode} and {@code equals}, whose
 * bootstrap ({@code java.lang.runtime.ObjectMethods#bootstrap}, matched by its full signature) the analysis does not
 * model. For each such site of a reached method it generates the statements {@link ObjectMethodsSiteModel} decides
 * (the component reads through the site's own getter handles and the calls on the components) and adds them to every
 * context of the method, so the calls dispatch on the components' objects like any call. The sites, the site of each
 * generated call and the refused sites are stored in the analysis result as {@link ObjectMethodsSites}.
 */
public final class ObjectMethodsPlugin implements Plugin {

    /** The bootstrap, in the analysis's signature form. */
    private static final String BOOTSTRAP = bootstrapSignature();

    private @Nullable Solver solver;
    private @Nullable TypeSystem typeSystem;
    private @Nullable MethodRef objectToString;
    private @Nullable MethodRef objectHashCode;
    private @Nullable MethodRef objectEquals;
    private @Nullable JClass bootstrapClass;
    private @Nullable ClassType stringType;
    private final ObjectMethodsSites sites = new ObjectMethodsSites();
    private final Map<JMethod, List<Stmt>> generated = new HashMap<>();
    private int temporaries;

    /** Creates the plugin; the analysis instantiates it by name. */
    public ObjectMethodsPlugin() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        final ClassHierarchy classes = solver.getHierarchy();
        this.typeSystem = solver.getTypeSystem();
        final JClass object = required(classes.getJREClass(Object.class.getName()), Object.class.getName());
        this.objectToString = declared(object, "java.lang.String toString()");
        this.objectHashCode = declared(object, "int hashCode()");
        this.objectEquals = declared(object, "boolean equals(java.lang.Object)");
        this.bootstrapClass = classes.getJREClass(ObjectMethods.class.getName());
        this.stringType = solver.getTypeSystem().getClassType(String.class.getName());
    }

    @Override
    public void onStart() {
        CallGraphDump.require(this.solver).getResult().storeResult(ObjectMethodsSites.KEY, this.sites);
    }

    @Override
    public void onNewStmt(final Stmt stmt, final JMethod container) {
        if (stmt instanceof Invoke site
                && site.getInvokeExp() instanceof InvokeDynamic dynamic
                && isBootstrap(dynamic)) {
            final List<Stmt> statements = new ArrayList<>();
            final List<Invoke> calls = new ArrayList<>();
            final ObjectMethodsSiteModel.Refusal refusal = this.generate(site, dynamic, container, statements, calls);
            if (refusal != null) {
                this.sites.addRefused(site, refusal);
            } else {
                this.sites.addModelled(site, calls);
                this.generated
                        .computeIfAbsent(container, key -> new ArrayList<>())
                        .addAll(statements);
            }
        }
    }

    @Override
    public void onNewCSMethod(final CSMethod csMethod) {
        final List<Stmt> statements = this.generated.get(csMethod.getMethod());
        if (statements != null) {
            CallGraphDump.require(this.solver).addStmts(csMethod, statements);
        }
    }

    /**
     * Releases the generated statements. A method may receive a new context until the fixpoint, and the analysis has
     * no hook for the last context of a method, so the statements are kept until the analysis finishes.
     */
    @Override
    public void onFinish() {
        this.generated.clear();
    }

    private static boolean isBootstrap(final InvokeDynamic dynamic) {
        final JMethod bootstrap = dynamic.getBootstrapMethodRef().resolveNullable();
        return bootstrap != null && bootstrap.getSignature().equals(BOOTSTRAP);
    }

    /** Generates a site's statements and calls, or returns why the site is refused. */
    private ObjectMethodsSiteModel.@Nullable Refusal generate(
            final Invoke site,
            final InvokeDynamic dynamic,
            final JMethod container,
            final List<Stmt> statements,
            final List<Invoke> calls) {
        final List<Literal> literals = dynamic.getBootstrapArgs();
        final ObjectMethodsSiteModel.Outcome outcome = ObjectMethodsSiteModel.model(
                dynamic.getMethodName(),
                dynamic.getArgs().size(),
                site.getResult() != null,
                literals.stream().map(ObjectMethodsPlugin::argument).toList());
        if (outcome instanceof ObjectMethodsSiteModel.Refused refused) {
            return refused.refusal();
        }
        final ObjectMethodsSiteModel.Site model = (ObjectMethodsSiteModel.Site) outcome;
        final Type record = ((ClassLiteral) literals.get(0)).getTypeValue();
        final Var receiver = this.temporary(container, record);
        statements.add(new Copy(receiver, dynamic.getArg(0)));
        // The other record of equals, read only after the bootstrap's class test: its argument cast to the record. The
        // other methods have none.
        Var other = null;
        if (model.method() == ObjectMethodsSiteModel.Method.EQUALS) {
            other = this.temporary(container, record);
            statements.add(new Cast(other, new CastExp(dynamic.getArg(1), record)));
        }
        for (int component = 0; component < model.calls().size(); component++) {
            final MethodHandle getter = (MethodHandle) literals.get(component + 2);
            final ObjectMethodsSiteModel.Call call = model.calls().get(component);
            if (call == ObjectMethodsSiteModel.Call.NONE) {
                continue;
            }
            final Var value = this.read(getter, receiver, container, statements, calls);
            final InvokeExp exp = this.call(call, getter, value, other, container, statements, calls);
            if (exp == null) {
                return ObjectMethodsSiteModel.Refusal.PRIMITIVE_HELPER;
            }
            final Invoke generatedCall = new Invoke(container, exp);
            generatedCall.setLineNumber(site.getLineNumber());
            statements.add(generatedCall);
            calls.add(generatedCall);
        }
        final Var result = site.getResult();
        if (model.stringResult() && result != null) {
            final New string = new New(container, result, new NewInstance(require(this.stringType)));
            string.setLineNumber(site.getLineNumber());
            statements.add(string);
        }
        return null;
    }

    /**
     * The call on a component, or null when the analysed JDK lacks the static helper of a primitive component. The
     * component of the other record is read only for the calls of {@code equals}.
     */
    private @Nullable InvokeExp call(
            final ObjectMethodsSiteModel.Call call,
            final MethodHandle getter,
            final Var value,
            final @Nullable Var other,
            final JMethod container,
            final List<Stmt> statements,
            final List<Invoke> calls) {
        return switch (call) {
            case REFERENCE_TO_STRING -> new InvokeVirtual(require(this.objectToString), value, List.of());
            case REFERENCE_HASH_CODE -> new InvokeVirtual(require(this.objectHashCode), value, List.of());
            case REFERENCE_EQUALS -> this.referenceEquals(getter, value, other, container, statements, calls);
            case PRIMITIVE_HASH_CODE -> {
                final PrimitiveType type = (PrimitiveType) value.getType();
                final MethodRef hasher = staticHelper(
                        require(this.typeSystem).getBoxedType(type).getJClass(),
                        "int hashCode(" + type.getName() + ")");
                yield hasher == null ? null : new InvokeStatic(hasher, List.of(value));
            }
            case PRIMITIVE_EQUALS -> {
                final PrimitiveType type = (PrimitiveType) value.getType();
                final MethodRef equality =
                        staticHelper(this.bootstrapClass, "boolean eq(" + type.getName() + "," + type.getName() + ")");
                yield equality == null
                        ? null
                        : new InvokeStatic(
                                equality, List.of(value, this.readOther(getter, other, container, statements, calls)));
            }
            case NONE -> throw new IllegalArgumentException("a component without a call has no call");
        };
    }

    /** The component's virtual {@code equals}, with the other record's component as the argument. */
    private InvokeExp referenceEquals(
            final MethodHandle getter,
            final Var value,
            final @Nullable Var other,
            final JMethod container,
            final List<Stmt> statements,
            final List<Invoke> calls) {
        final Var otherValue = this.readOther(getter, other, container, statements, calls);
        return new InvokeVirtual(require(this.objectEquals), value, List.of(otherValue));
    }

    /** Applies a getter handle to the other record of an {@code equals} site, which only that method has. */
    private Var readOther(
            final MethodHandle getter,
            final @Nullable Var other,
            final JMethod container,
            final List<Stmt> statements,
            final List<Invoke> calls) {
        if (other == null) {
            throw new IllegalStateException("only an equals site compares with another record");
        }
        return this.read(getter, other, container, statements, calls);
    }

    /**
     * Applies a getter handle to a record variable and returns the component variable. A method handle getter is a
     * call the bootstrap makes, so it joins the site's generated calls.
     */
    private Var read(
            final MethodHandle getter,
            final Var base,
            final JMethod container,
            final List<Stmt> statements,
            final List<Invoke> calls) {
        if (getter.getKind() == MethodHandle.Kind.REF_getField) {
            final Var value = this.temporary(container, getter.getFieldRef().getType());
            statements.add(new LoadField(value, new InstanceFieldAccess(getter.getFieldRef(), base)));
            return value;
        }
        final MethodRef method = getter.getMethodRef();
        final Var value = this.temporary(container, method.getReturnType());
        final InvokeExp exp = switch (getter.getKind()) {
            case REF_invokeVirtual -> new InvokeVirtual(method, base, List.of());
            case REF_invokeInterface -> new InvokeInterface(method, base, List.of());
            case REF_invokeSpecial -> new InvokeSpecial(method, base, List.of());
            default -> new InvokeStatic(method, List.of(base));
        };
        final Invoke getterCall = new Invoke(container, exp, value);
        statements.add(getterCall);
        calls.add(getterCall);
        return value;
    }

    /** What a bootstrap argument is for the model; a getter must take exactly the record and return a value. */
    private static ObjectMethodsSiteModel.Argument argument(final Literal literal) {
        final ObjectMethodsSiteModel.Shape shape;
        boolean primitive = false;
        if (literal instanceof ClassLiteral) {
            shape = ObjectMethodsSiteModel.Shape.CLASS_LITERAL;
        } else if (literal instanceof StringLiteral) {
            shape = ObjectMethodsSiteModel.Shape.STRING;
        } else if (literal instanceof MethodHandle handle) {
            switch (handle.getKind()) {
                case REF_getField -> {
                    shape = ObjectMethodsSiteModel.Shape.FIELD_GETTER;
                    primitive = handle.getFieldRef().getType() instanceof PrimitiveType;
                }
                case REF_invokeVirtual, REF_invokeInterface, REF_invokeSpecial, REF_invokeStatic -> {
                    final MethodRef method = handle.getMethodRef();
                    final int parameters = handle.getKind() == MethodHandle.Kind.REF_invokeStatic ? 1 : 0;
                    final boolean getter = method.getParameterTypes().size() == parameters
                            && !(method.getReturnType() instanceof VoidType);
                    shape = getter ? ObjectMethodsSiteModel.Shape.METHOD_GETTER : ObjectMethodsSiteModel.Shape.OTHER;
                    primitive = method.getReturnType() instanceof PrimitiveType;
                }
                default -> shape = ObjectMethodsSiteModel.Shape.OTHER;
            }
        } else {
            shape = ObjectMethodsSiteModel.Shape.OTHER;
        }
        return new ObjectMethodsSiteModel.Argument(shape, primitive);
    }

    private Var temporary(final JMethod container, final Type type) {
        return new Var(container, "%objectmethods" + this.temporaries++, type, -1);
    }

    private static @Nullable MethodRef staticHelper(final @Nullable JClass owner, final String subsignature) {
        if (owner == null) {
            return null;
        }
        final JMethod method = owner.getDeclaredMethod(Subsignature.get(subsignature));
        return method == null || !method.isStatic() ? null : method.getRef();
    }

    private static MethodRef declared(final JClass owner, final String subsignature) {
        return required(owner.getDeclaredMethod(Subsignature.get(subsignature)), owner.getName() + " " + subsignature)
                .getRef();
    }

    private static <T> T required(final @Nullable T value, final String what) {
        if (value == null) {
            throw new IllegalStateException("the analysed JDK has no " + what);
        }
        return value;
    }

    private static <T> T require(final @Nullable T value) {
        if (value == null) {
            throw new IllegalStateException("the analysis did not set the solver");
        }
        return value;
    }

    /** The bootstrap's signature, built from the JDK method itself so that a wrong parameter list cannot compile in. */
    private static String bootstrapSignature() {
        final java.lang.reflect.Method bootstrap;
        try {
            bootstrap = ObjectMethods.class.getMethod(
                    "bootstrap",
                    MethodHandles.Lookup.class,
                    String.class,
                    TypeDescriptor.class,
                    Class.class,
                    String.class,
                    java.lang.invoke.MethodHandle[].class);
        } catch (final NoSuchMethodException e) {
            throw new IllegalStateException("the JDK has no ObjectMethods#bootstrap of the record methods", e);
        }
        return "<" + bootstrap.getDeclaringClass().getName() + ": "
                + bootstrap.getReturnType().getTypeName() + " "
                + bootstrap.getName() + "("
                + Arrays.stream(bootstrap.getParameterTypes())
                        .map(Class::getTypeName)
                        .collect(Collectors.joining(","))
                + ")>";
    }
}
