package de.timscho.mccallgraphs.solve;

import java.io.Externalizable;
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Subsignature;
import pascal.taie.language.type.Type;

/**
 * The classes of the analysed world whose instances Java deserialization can create without an allocation in code, and
 * the constructors it runs on each, as the JDK's {@code ObjectStreamClass} decides them. It is an over-approximation:
 * every class the JDK could instantiate from some stream is in it, while a check of the JDK that only refuses more
 * classes (the accessible-constructor check of every serializable superclass, which a system property turns off) is
 * left out.
 *
 * <ul>
 *   <li>{@link #ordinary()}: the objects {@code ObjectStreamClass#newInstance} returns. An externalizable class (not a
 *       record) with a public no-arg constructor of its own, which runs; a serializable class (not externalizable, not a
 *       record) whose first non-serializable superclass declares a no-arg constructor that is not private and is
 *       public, protected or in the class's own package, which runs on the object. A class whose superclass chain
 *       leaves the analysed world before it meets a non-serializable class is kept, without a constructor.
 *   <li>{@link #records()}: the objects {@code ObjectInputStream#readRecord} returns, every serializable record class
 *       (an externalizable record too, as the JDK reads every record by its canonical constructor), with that
 *       constructor: the one whose parameter types are the record's instance field types in order, or, when the
 *       analysed class declares none such, every constructor of the record.
 * </ul>
 *
 * <p>Neither holds an interface, an abstract class, a phantom class, an enum (the JDK reads an enum constant by name),
 * or the classes {@code readOrdinaryObject} refuses before it instantiates ({@code String}, {@code Class} and
 * {@code ObjectStreamClass}). Dynamic proxy classes and hidden classes are not in the analysed world, so they are not
 * either.
 *
 * @param ordinary the classes {@code newInstance} instantiates, by class name
 * @param records the record classes {@code readRecord} instantiates, by class name
 */
record DeserializableClasses(List<Instantiation> ordinary, List<Instantiation> records) {

    /** The classes {@code readOrdinaryObject} refuses before it instantiates one. */
    private static final Set<String> REFUSED =
            Set.of(String.class.getName(), Class.class.getName(), ObjectStreamClass.class.getName());

    private static final String RECORD = Record.class.getName();

    /**
     * One class deserialization instantiates.
     *
     * @param type the class of the created object
     * @param constructors the constructors that run on the object, each with it as its receiver
     */
    record Instantiation(JClass type, List<JMethod> constructors) {}

    /** Creates the lists, copying them. */
    DeserializableClasses {
        ordinary = List.copyOf(ordinary);
        records = List.copyOf(records);
    }

    /** The deserializable classes of the hierarchy, each list ordered by class name. */
    static DeserializableClasses of(final ClassHierarchy hierarchy) {
        final JClass serializable = jreClass(hierarchy, Serializable.class);
        final JClass externalizable = jreClass(hierarchy, Externalizable.class);
        final JClass enumClass = jreClass(hierarchy, Enum.class);
        final List<Instantiation> ordinary = new ArrayList<>();
        final List<Instantiation> records = new ArrayList<>();
        hierarchy
                .allClasses()
                .filter(type -> !type.isInterface() && !type.isAbstract() && !type.isPhantom())
                .filter(type -> hierarchy.isSubclass(serializable, type) && !hierarchy.isSubclass(enumClass, type))
                .filter(type -> !REFUSED.contains(type.getName()))
                .sorted(Comparator.comparing(JClass::getName))
                .forEach(type -> {
                    if (isRecord(type)) {
                        records.add(new Instantiation(type, recordConstructors(type)));
                    } else if (hierarchy.isSubclass(externalizable, type)) {
                        final JMethod constructor = type.getDeclaredMethod(Subsignature.getNoArgInit());
                        if (constructor != null && constructor.isPublic()) {
                            ordinary.add(new Instantiation(type, List.of(constructor)));
                        }
                    } else {
                        final @Nullable Instantiation instantiation =
                                serializableInstantiation(type, serializable, hierarchy);
                        if (instantiation != null) {
                            ordinary.add(instantiation);
                        }
                    }
                });
        return new DeserializableClasses(ordinary, records);
    }

    /** The analysed world's class of a JDK class the model names; a world without it cannot be modelled. */
    private static JClass jreClass(final ClassHierarchy hierarchy, final Class<?> type) {
        final @Nullable JClass jreClass = hierarchy.getJREClass(type.getName());
        if (jreClass == null) {
            throw new IllegalStateException("the analysed world has no class " + type.getName());
        }
        return jreClass;
    }

    private static boolean isRecord(final JClass type) {
        final JClass superClass = type.getSuperClass();
        return superClass != null && superClass.getName().equals(RECORD);
    }

    /**
     * The instantiation of a serializable, not externalizable class: the no-arg constructor of its first
     * non-serializable superclass, or none when that constructor is missing or not accessible to the class (the JDK
     * then refuses the class), or the object alone when the superclass chain leaves the analysed world first.
     */
    private static @Nullable Instantiation serializableInstantiation(
            final JClass type, final JClass serializable, final ClassHierarchy hierarchy) {
        JClass initial = type;
        while (initial != null && !initial.isPhantom() && hierarchy.isSubclass(serializable, initial)) {
            initial = initial.getSuperClass();
        }
        if (initial == null || initial.isPhantom()) {
            return new Instantiation(type, List.of());
        }
        final JMethod constructor = initial.getDeclaredMethod(Subsignature.getNoArgInit());
        return constructor != null && isAccessible(constructor, type)
                ? new Instantiation(type, List.of(constructor))
                : null;
    }

    /** Whether a superclass constructor is accessible to the class as the JDK's serialization constructor needs it. */
    private static boolean isAccessible(final JMethod constructor, final JClass type) {
        return !constructor.isPrivate()
                && (constructor.isPublic()
                        || constructor.isProtected()
                        || samePackage(type, constructor.getDeclaringClass()));
    }

    /** Whether both classes lie in one runtime package: one class loader and one package name. */
    static boolean samePackage(final JClass first, final JClass second) {
        return first.getClassLoader().equals(second.getClassLoader())
                && packageName(first).equals(packageName(second));
    }

    private static String packageName(final JClass type) {
        final int dot = type.getName().lastIndexOf('.');
        return dot < 0 ? "" : type.getName().substring(0, dot);
    }

    /** The canonical constructor of a record class, or every constructor when no constructor matches its fields. */
    private static List<JMethod> recordConstructors(final JClass type) {
        final List<Type> components = new ArrayList<>();
        for (final JField field : type.getDeclaredFields()) {
            if (!field.isStatic()) {
                components.add(field.getType());
            }
        }
        final List<JMethod> constructors = new ArrayList<>();
        for (final JMethod method : type.getDeclaredMethods()) {
            if (method.isConstructor()) {
                if (method.getParamTypes().equals(components)) {
                    return List.of(method);
                }
                constructors.add(method);
            }
        }
        return constructors;
    }
}
