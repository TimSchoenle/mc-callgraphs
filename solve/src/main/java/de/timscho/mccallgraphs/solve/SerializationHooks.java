package de.timscho.mccallgraphs.solve;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Subsignature;
import pascal.taie.language.type.ReferenceType;
import pascal.taie.language.type.Type;

/**
 * The serialization hooks {@code ObjectStreamClass} calls reflectively on an object being written or read, through a
 * {@code Method} it looked up on the descriptor's class, and the methods each hook is on an object of a given class.
 * The lookups are the JDK's {@code getPrivateMethod} and {@code getInheritableMethod}; the targets over-approximate
 * them where the JDK refuses more (an externalizable class's or a record's private hooks, an enum's hooks).
 */
enum SerializationHooks {

    /**
     * {@code invokeWriteObject(Object, ObjectOutputStream)}: called once per class data slot, whose descriptor is the
     * object's class or one of its serializable superclasses, so the targets are the private instance
     * {@code void writeObject(ObjectOutputStream)} each of those classes declares. The stream is the hook's argument.
     */
    WRITE_OBJECT(
            "<java.io.ObjectStreamClass: void invokeWriteObject(java.lang.Object,java.io.ObjectOutputStream)>",
            "void writeObject(java.io.ObjectOutputStream)",
            "writeObject",
            ObjectOutputStream.class.getName(),
            true),

    /**
     * {@code invokeWriteReplace(Object)}: called with the descriptor of the object's own class, so the target is the
     * {@code Object writeReplace()} the class declares or inherits (the nearest declaration by name and parameters):
     * none when that declaration is static, abstract, has another return type, is private to a superclass or is
     * package-private in another package. Its result is the invoker's result, which the stream writes in the object's
     * place.
     */
    WRITE_REPLACE(
            "<java.io.ObjectStreamClass: java.lang.Object invokeWriteReplace(java.lang.Object)>",
            "java.lang.Object writeReplace()",
            "writeReplace",
            "",
            false),

    /** {@code invokeReadObject(Object, ObjectInputStream)}: as {@link #WRITE_OBJECT}, for {@code readObject}. */
    READ_OBJECT(
            "<java.io.ObjectStreamClass: void invokeReadObject(java.lang.Object,java.io.ObjectInputStream)>",
            "void readObject(java.io.ObjectInputStream)",
            "readObject",
            ObjectInputStream.class.getName(),
            true),

    /** {@code invokeReadObjectNoData(Object)}: as {@link #WRITE_OBJECT}, for {@code void readObjectNoData()}. */
    READ_OBJECT_NO_DATA(
            "<java.io.ObjectStreamClass: void invokeReadObjectNoData(java.lang.Object)>",
            "void readObjectNoData()",
            "readObjectNoData",
            "",
            true),

    /** {@code invokeReadResolve(Object)}: as {@link #WRITE_REPLACE}, for {@code Object readResolve()}. */
    READ_RESOLVE(
            "<java.io.ObjectStreamClass: java.lang.Object invokeReadResolve(java.lang.Object)>",
            "java.lang.Object readResolve()",
            "readResolve",
            "",
            false);

    private final String invoker;
    private final String hook;
    private final String name;
    private final String parameters;
    private final boolean perSlot;

    SerializationHooks(
            final String invoker,
            final String hook,
            final String name,
            final String parameters,
            final boolean perSlot) {
        this.invoker = invoker;
        this.hook = hook;
        this.name = name;
        this.parameters = parameters;
        this.perSlot = perSlot;
    }

    /** The signature of the {@code ObjectStreamClass} method that calls the hook. */
    String invoker() {
        return this.invoker;
    }

    /** The hook of an invoker signature, or null when the signature is no invoker. */
    static @Nullable SerializationHooks ofInvoker(final String signature) {
        for (final SerializationHooks hooks : values()) {
            if (hooks.invoker.equals(signature)) {
                return hooks;
            }
        }
        return null;
    }

    /**
     * The methods the hook calls on an object of the class: none when the class is not serializable, as
     * {@code ObjectStreamClass} looks up no hook for such a class.
     */
    List<JMethod> targets(final JClass type, final ClassHierarchy hierarchy) {
        final @Nullable JClass serializable = hierarchy.getJREClass(Serializable.class.getName());
        if (serializable == null || !hierarchy.isSubclass(serializable, type)) {
            return List.of();
        }
        return this.perSlot ? this.slotTargets(type, serializable, hierarchy) : this.inheritedTarget(type);
    }

    private List<JMethod> slotTargets(final JClass type, final JClass serializable, final ClassHierarchy hierarchy) {
        final List<JMethod> targets = new ArrayList<>();
        for (JClass slot = type;
                slot != null && hierarchy.isSubclass(serializable, slot);
                slot = slot.getSuperClass()) {
            final JMethod method = slot.getDeclaredMethod(Subsignature.get(this.hook));
            if (method != null && method.isPrivate() && !method.isStatic()) {
                targets.add(method);
            }
        }
        return targets;
    }

    /**
     * The hook the nearest class declaring a method of the hook's name and parameters has, when the JDK accepts it.
     * When that class declares several such methods, {@code getDeclaredMethod} returns one whose return type every
     * other's is assignable to, if there is one. A reference return type other than {@code Object} beside the
     * {@code Object} one (a covariant return beside its bridge) is such a type, so the JDK gets it and refuses it for
     * its return type: no target. Any other set (a primitive return beside the {@code Object} one, only in hand-made
     * class files) keeps the {@code Object} one, an over-approximation of the JDK's arbitrary pick.
     */
    private List<JMethod> inheritedTarget(final JClass type) {
        for (JClass declaring = type; declaring != null; declaring = declaring.getSuperClass()) {
            final List<JMethod> declared = new ArrayList<>();
            for (final JMethod method : declaring.getDeclaredMethods()) {
                if (method.getName().equals(this.name)
                        && method.getParamTypes().stream()
                                .map(Type::getName)
                                .collect(Collectors.joining(","))
                                .equals(this.parameters)) {
                    declared.add(method);
                }
            }
            if (declared.stream().anyMatch(SerializationHooks::hasCovariantReturn)) {
                return List.of();
            }
            if (!declared.isEmpty()) {
                final JClass owner = declaring;
                return declared.stream()
                        .filter(method -> method.getSubsignature().toString().equals(this.hook)
                                && isInheritable(method, type, owner))
                        .toList();
            }
        }
        return List.of();
    }

    /** Whether the method returns a reference type other than {@code Object}, which the JDK's lookup prefers. */
    private static boolean hasCovariantReturn(final JMethod method) {
        return method.getReturnType() instanceof ReferenceType returned
                && !returned.getName().equals(Object.class.getName());
    }

    private static boolean isInheritable(final JMethod method, final JClass type, final JClass declaring) {
        if (method.isStatic() || method.isAbstract()) {
            return false;
        }
        if (method.isPublic() || method.isProtected()) {
            return true;
        }
        if (method.isPrivate()) {
            return declaring.equals(type);
        }
        return DeserializableClasses.samePackage(declaring, type);
    }

    /** Whether the invoker's second parameter, the stream, is the hook's argument. */
    boolean passesStream() {
        return !this.parameters.isEmpty();
    }

    /** Whether the hook's result is the invoker's result. */
    boolean returnsResult() {
        return !this.perSlot;
    }
}
