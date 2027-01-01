package de.timscho.mccallgraphs.packer;

import java.lang.classfile.TypeKind;

/** Descriptors of a class file as the solver writes them: {@code [Ljava/lang/String;} as {@code java.lang.String[]}. */
final class Signatures {

    private Signatures() {}

    /** The name of the type a field's descriptor gives. */
    static String type(final String descriptor) {
        int arrays = 0;
        while (descriptor.charAt(arrays) == '[') {
            arrays++;
        }
        final String name = descriptor.charAt(arrays) == 'L'
                ? Latin.of(descriptor.substring(arrays + 1, descriptor.length() - 1))
                        .replace('/', '.')
                : TypeKind.fromDescriptor(descriptor.substring(arrays))
                        .upperBound()
                        .displayName();
        return name + "[]".repeat(arrays);
    }

    /** The name of the type a method gives back. */
    static String result(final String descriptor) {
        return type(descriptor.substring(descriptor.indexOf(')') + 1));
    }

    /** The names of the types a method takes, split by commas. */
    static String parameters(final String descriptor) {
        final StringBuilder names = new StringBuilder();
        int at = 1;
        while (descriptor.charAt(at) != ')') {
            int end = at;
            while (descriptor.charAt(end) == '[') {
                end++;
            }
            end = descriptor.charAt(end) == 'L' ? descriptor.indexOf(';', end) + 1 : end + 1;
            names.append(names.isEmpty() ? "" : ",").append(type(descriptor.substring(at, end)));
            at = end;
        }
        return names.toString();
    }
}
