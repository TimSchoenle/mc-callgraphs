package de.timscho.mccallgraphs.rules;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Signature;
import java.lang.reflect.AccessFlag;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The classes whose values Gson can write, from some first ones on: the types of their instance fields that are not
 * transient, of the class and of all above it, with their type arguments; for each declared class every class below it.
 * Object, and a type argument that says nothing, are open: then no class can be ruled out.
 */
final class WrittenTypes {
    private static final String TREE = "com/google/gson/JsonElement";

    private final ClassTable classes;
    private final ClassFiles files;

    /** Each class with the place that led to it. */
    private final Map<String, String> found = new TreeMap<>();

    private final Map<String, Set<String>> containers = new TreeMap<>();
    private final Set<String> open = new TreeSet<>();
    private final Deque<String> todo = new ArrayDeque<>();
    private final Map<String, Optional<ClassModel>> read;

    private WrittenTypes(
            final ClassTable classes, final ClassFiles files, final Map<String, Optional<ClassModel>> read) {
        this.classes = classes;
        this.files = files;
        this.read = read;
    }

    /** Finds the types for other first ones, and reads no class file again. */
    static final class Finder {
        private final ClassTable classes;
        private final ClassFiles files;
        private final Map<String, Optional<ClassModel>> read = new HashMap<>();

        Finder(final ClassTable classes, final ClassFiles files) {
            this.classes = classes;
            this.files = files;
        }

        /** The types from these on, {@link Seed#text sorted by their text}. */
        WrittenTypes from(final Collection<Seed> seeds) throws StandsDownException {
            final WrittenTypes types = new WrittenTypes(this.classes, this.files, this.read);
            seeds.stream().sorted().forEach(types::start);
            while (!types.todo.isEmpty()) {
                types.fields(types.todo.remove());
            }
            if (!types.open.isEmpty()) {
                throw new StandsDownException(
                        "an open type: " + types.open.iterator().next());
            }
            return types;
        }
    }

    /**
     * Where a value that is written comes from.
     *
     * @param kind whether the class is known exactly, could be one below, or stands in a field
     * @param name the class, or the field {@code a/b/C#f:I}
     */
    record Seed(Kind kind, String name) implements Comparable<Seed> {
        enum Kind {
            EXACT(""),
            OR_BELOW("+"),
            FIELD("F:");

            private final String sign;

            Kind(final String sign) {
                this.sign = sign;
            }
        }

        String text() {
            return this.kind.sign + this.name;
        }

        @Override
        public int compareTo(final Seed other) {
            return this.text().compareTo(other.text());
        }
    }

    /** The fields that hold a collection, each with the classes its declaration names. */
    Map<String, Set<String>> containers() {
        return this.containers;
    }

    int size() {
        return this.found.size();
    }

    Set<String> records() {
        final Set<String> records = new HashSet<>(this.found.keySet());
        records.removeIf(name -> !this.classes.isRecord(name));
        return records;
    }

    /** What was found, a row for each class and each field with a collection. */
    List<String> rows() {
        final List<String> rows = new ArrayList<>();
        this.found.forEach(
                (name, from) -> rows.add(name + "\t" + (this.classes.isRecord(name) ? "record" : "-") + "\t" + from));
        this.containers.forEach((field, elements) -> rows.add("FIELD\t" + field + "\t" + String.join(",", elements)));
        return rows;
    }

    private void start(final Seed seed) {
        switch (seed.kind) {
            case EXACT -> this.add(seed.name, "seed");
            case OR_BELOW -> this.declared(seed.name, "seed");
            case FIELD -> this.startField(seed.name);
        }
    }

    private void startField(final String key) {
        final String owner = key.substring(0, key.indexOf('#'));
        this.read(owner)
                .flatMap(type -> type.fields().stream()
                        .filter(field -> key(owner, field).equals(key))
                        .findFirst())
                .ifPresentOrElse(field -> this.field(owner, field), () -> this.open.add("no class file with " + key));
    }

    private Optional<ClassModel> read(final String name) {
        return this.read.computeIfAbsent(name, this.files::read);
    }

    private static String key(final String owner, final FieldModel field) {
        return owner + "#" + Latin.of(field.fieldName().stringValue()) + ":"
                + Latin.of(field.fieldType().stringValue());
    }

    private void add(final String name, final String from) {
        if (this.found.putIfAbsent(name, from) == null) {
            this.todo.add(name);
        }
    }

    /** A value declared with this class: it and every class below it. */
    private void declared(final String name, final String from) {
        if (name.equals("java/lang/Object")) {
            this.open.add("Object at " + from);
        } else if (!this.classes.supers(name).contains(TREE) && !this.classes.isCollection(name)) {
            new TreeSet<>(this.classes.subs(name)).forEach(one -> this.add(one, from));
        }
    }

    private void fields(final String name) {
        final Optional<ClassModel> file = this.read(name);
        if (file.isEmpty() || this.classes.supers(name).contains("java/lang/Enum")) {
            // Of an enum the name is written. For a class of the runtime Gson has an adapter, or it fails on its
            // fields.
            return;
        }
        final ClassModel type = file.get();
        for (final FieldModel field : type.fields()) {
            if (!field.flags().has(AccessFlag.STATIC)
                    && !field.flags().has(AccessFlag.TRANSIENT)
                    && !field.flags().has(AccessFlag.SYNTHETIC)) {
                this.field(name, field);
            }
        }
        type.superclass().ifPresent(up -> this.add(Latin.of(up.asInternalName()), "above " + name));
        type.findAttribute(Attributes.signature())
                .ifPresent(one -> this.arguments(one.asClassSignature().superclassSignature(), "above " + name));
    }

    private void field(final String owner, final FieldModel field) {
        final Signature type = field.findAttribute(Attributes.signature())
                .map(one -> one.asTypeSignature())
                .orElseGet(() -> Signature.of(field.fieldTypeSymbol()));
        this.type(type, owner + "." + Latin.of(field.fieldName().stringValue()));
        final Set<String> elements = new TreeSet<>();
        if (this.elements(type, elements)) {
            this.containers.put(key(owner, field), elements);
        }
    }

    private static String name(final Signature.ClassTypeSig type) {
        return Latin.of(Types.plain(type.classDesc().descriptorString()));
    }

    /** Collects the classes in the type that are no collection; true if there is a collection in it. */
    private boolean elements(final Signature type, final Set<String> elements) {
        return switch (type) {
            case Signature.ArrayTypeSig array -> this.elements(array.componentSignature(), elements);
            case Signature.ClassTypeSig one -> {
                boolean has = this.classes.isCollection(name(one));
                if (!has) {
                    elements.add(name(one));
                }
                for (final Signature.TypeArg argument : one.typeArgs()) {
                    has |= argument instanceof Signature.TypeArg.Bounded bounded
                            && this.elements(bounded.boundType(), elements);
                }
                yield has;
            }
            default -> false;
        };
    }

    private void type(final Signature type, final String from) {
        switch (type) {
            case Signature.BaseTypeSig _ -> {
                // a number holds no object
            }
            case Signature.ArrayTypeSig array -> this.type(array.componentSignature(), from);
            case Signature.TypeVarSig variable ->
                this.open.add("type variable " + variable.identifier() + " at " + from);
            case Signature.ClassTypeSig one -> {
                if (this.classes.isCollection(name(one)) && one.typeArgs().isEmpty()) {
                    this.open.add(name(one) + " without type arguments at " + from);
                }
                this.declared(name(one), from);
                this.arguments(one, from);
            }
        }
    }

    private void arguments(final Signature.ClassTypeSig type, final String from) {
        for (final Signature.TypeArg argument : type.typeArgs()) {
            switch (argument) {
                case Signature.TypeArg.Bounded bounded -> this.type(bounded.boundType(), from);
                case Signature.TypeArg.Unbounded _ -> this.open.add("? at " + from);
            }
        }
    }
}
