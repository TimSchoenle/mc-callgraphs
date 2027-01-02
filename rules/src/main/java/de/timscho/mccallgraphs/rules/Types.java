package de.timscho.mccallgraphs.rules;

import java.util.ArrayList;
import java.util.List;

/** Takes descriptors apart. */
final class Types {

    private Types() {}

    /** The descriptors of the parameters in a method's descriptor, or in a key that ends with one. */
    static List<String> parameters(final String descriptor) {
        final List<String> found = new ArrayList<>();
        final int end = descriptor.indexOf(')');
        int from = descriptor.indexOf('(') + 1;
        while (from < end) {
            int to = from;
            while (descriptor.charAt(to) == '[') {
                to++;
            }
            to = descriptor.charAt(to) == 'L' ? descriptor.indexOf(';', to) + 1 : to + 1;
            found.add(descriptor.substring(from, to));
            from = to;
        }
        return found;
    }

    /** The name of the class a descriptor names; any other descriptor stays as it is. */
    static String plain(final String descriptor) {
        return descriptor.charAt(0) == 'L' ? descriptor.substring(1, descriptor.length() - 1) : descriptor;
    }

    static String result(final String descriptor) {
        return descriptor.substring(descriptor.indexOf(')') + 1);
    }

    /** What a method gives back, by {@link #plain}. */
    static String plainResult(final String descriptor) {
        return plain(result(descriptor));
    }

    static boolean isObject(final String descriptor) {
        return descriptor.charAt(0) == 'L' || descriptor.charAt(0) == '[';
    }
}
