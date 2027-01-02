package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The calls one invokedynamic site of the JDK's record method bootstrap ({@code java.lang.runtime.ObjectMethods}) makes,
 * decided from the site alone: its method name, its argument count and its bootstrap arguments (the record class, the
 * component names and one getter handle per component).
 *
 * <p>The bootstrap builds {@code toString}, {@code hashCode} or {@code equals} of the record from its getters. A
 * reference component is handed to its own {@code toString} (through {@code String.valueOf}), {@code hashCode}
 * (through {@code Objects.hashCode}) or {@code equals} (through {@code Objects.equals}, with the component of the
 * other record as the argument): virtual calls that dispatch on the component's objects. A primitive component is
 * hashed by its box class's static {@code hashCode} and compared by the bootstrap's static {@code eq}; {@code toString}
 * formats it inside the concatenation without any call. {@code equals} reads the other record's components only after
 * its class test, so the other argument is cast to the record class. {@code toString} returns a new string.
 *
 * <p>Every component is visited, though {@code equals} stops at the first mismatch and a null component makes no
 * call: an over-approximation, so the calls are sound. A site of any other shape is refused with its reason.
 */
public final class ObjectMethodsSiteModel {

    private ObjectMethodsSiteModel() {}

    /** A record method the bootstrap builds, by the name and argument count of its site. */
    public enum Method {
        /** {@code toString(R)String}. */
        TO_STRING("toString", 1),
        /** {@code hashCode(R)int}. */
        HASH_CODE("hashCode", 1),
        /** {@code equals(R, Object)boolean}. */
        EQUALS("equals", 2);

        private final String siteName;
        private final int arguments;

        Method(final String siteName, final int arguments) {
            this.siteName = siteName;
            this.arguments = arguments;
        }
    }

    /** What a bootstrap argument is, as far as the model needs it. */
    public enum Shape {
        /** A class literal. */
        CLASS_LITERAL,
        /** A string constant. */
        STRING,
        /** A handle that reads an instance field of its one argument. */
        FIELD_GETTER,
        /** A handle that calls a method with its one argument as the receiver (or the only parameter). */
        METHOD_GETTER,
        /** Anything else. */
        OTHER
    }

    /**
     * One bootstrap argument.
     *
     * @param shape what it is
     * @param primitive for a getter, whether the component it yields is of a primitive type
     */
    public record Argument(Shape shape, boolean primitive) {}

    /** The call made for one component. */
    public enum Call {
        /** No call (a primitive component of {@code toString}). */
        NONE,
        /** The component's virtual {@code toString()}. */
        REFERENCE_TO_STRING,
        /** The component's virtual {@code hashCode()}. */
        REFERENCE_HASH_CODE,
        /** The static {@code hashCode} of the component's box class. */
        PRIMITIVE_HASH_CODE,
        /** The component's virtual {@code equals(Object)}, with the other record's component as the argument. */
        REFERENCE_EQUALS,
        /** The bootstrap's static {@code eq} on both records' components. */
        PRIMITIVE_EQUALS
    }

    /** Why a site is not modelled. */
    public enum Refusal {
        /** The site's method name is none of the three record methods. */
        METHOD_NAME,
        /** The site's argument count does not fit its method. */
        ARGUMENT_COUNT,
        /** The first bootstrap argument is not a class literal. */
        RECORD_CLASS,
        /** The second bootstrap argument is not a string. */
        NAMES,
        /** A component argument is not a getter handle. */
        GETTER,
        /** The static helper of a primitive component is not in the analysed JDK. */
        PRIMITIVE_HELPER;

        /**
         * Returns the reason as the unresolved list writes it after the bootstrap.
         *
         * @return the reason, one lower-case token
         */
        public String text() {
            return this.name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /** The model's answer for a site. */
    public sealed interface Outcome permits Site, Refused {}

    /**
     * A modelled site.
     *
     * @param method the record method
     * @param calls the call per component, in component order
     * @param stringResult whether the site's result receives a new string
     */
    public record Site(Method method, List<Call> calls, boolean stringResult) implements Outcome {

        /**
         * Creates the site.
         *
         * @param method the record method
         * @param calls the call per component, copied
         * @param stringResult whether the site's result receives a new string
         */
        public Site {
            calls = List.copyOf(calls);
        }
    }

    /**
     * A refused site.
     *
     * @param refusal the reason
     */
    public record Refused(Refusal refusal) implements Outcome {}

    /**
     * Models a site.
     *
     * @param methodName the site's method name
     * @param argumentCount the site's argument count
     * @param hasResult whether the site's result is stored
     * @param bootstrapArguments the site's bootstrap arguments, in order
     * @return the site, or the reason it is refused
     */
    public static Outcome model(
            final String methodName,
            final int argumentCount,
            final boolean hasResult,
            final List<Argument> bootstrapArguments) {
        final Method method = method(methodName);
        if (method == null) {
            return new Refused(Refusal.METHOD_NAME);
        }
        if (argumentCount != method.arguments) {
            return new Refused(Refusal.ARGUMENT_COUNT);
        }
        if (!hasShape(bootstrapArguments, 0, Shape.CLASS_LITERAL)) {
            return new Refused(Refusal.RECORD_CLASS);
        }
        if (!hasShape(bootstrapArguments, 1, Shape.STRING)) {
            return new Refused(Refusal.NAMES);
        }
        final List<Call> calls = new ArrayList<>(bootstrapArguments.size() - 2);
        for (final Argument getter : bootstrapArguments.subList(2, bootstrapArguments.size())) {
            if (getter.shape() != Shape.FIELD_GETTER && getter.shape() != Shape.METHOD_GETTER) {
                return new Refused(Refusal.GETTER);
            }
            calls.add(call(method, getter.primitive()));
        }
        return new Site(method, calls, method == Method.TO_STRING && hasResult);
    }

    private static @Nullable Method method(final String siteName) {
        for (final Method candidate : Method.values()) {
            if (candidate.siteName.equals(siteName)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean hasShape(final List<Argument> arguments, final int index, final Shape shape) {
        return arguments.size() > index && arguments.get(index).shape() == shape;
    }

    private static Call call(final Method method, final boolean primitive) {
        return switch (method) {
            case TO_STRING -> primitive ? Call.NONE : Call.REFERENCE_TO_STRING;
            case HASH_CODE -> primitive ? Call.PRIMITIVE_HASH_CODE : Call.REFERENCE_HASH_CODE;
            case EQUALS -> primitive ? Call.PRIMITIVE_EQUALS : Call.REFERENCE_EQUALS;
        };
    }
}
