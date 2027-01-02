package de.timscho.mccallgraphs.solve;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import pascal.taie.World;
import pascal.taie.ir.IR;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/** The methods of the world that stands, each found by its key, and their bodies as the code facts write them. */
final class BodyWorld {
    private final Map<String, JMethod> methods = new HashMap<>();
    private final Map<String, Integer> fields = new HashMap<>();

    private BodyWorld() {}

    /**
     * Takes the methods of the world.
     *
     * @param fields the rows of the graph's list of fields; the number of a field is its place in it
     */
    static BodyWorld of(final List<String> fields) {
        final BodyWorld world = new BodyWorld();
        for (final String field : fields) {
            world.fields.put(field.substring(0, field.lastIndexOf(' ')), world.fields.size());
        }
        for (final JClass type : World.get().getClassHierarchy().allClasses().toList()) {
            for (final JMethod method : type.getDeclaredMethods()) {
                world.methods.put(bytes(CallGraphDump.key(method)), method);
            }
        }
        return world;
    }

    /** The body of a method, or null if the world has no such method. It is not kept, as all together take gigabytes. */
    BodyFiles.@Nullable Body body(final String key) {
        final JMethod method = this.methods.get(key);
        if (method == null) {
            return null;
        }
        final RawFacts2.Code code = RawFacts2.rowsOf(CallGraphDump.key(method), method, ir(method), this::number);
        final StringBuilder rows = new StringBuilder(code.head());
        code.statements().forEach(rows::append);
        code.handlers().forEach(rows::append);
        return new BodyFiles.Body(bytes(rows.toString()), code.statements().size());
    }

    /** A method of a class file is built here, as the method itself would keep what it builds. */
    private static IR ir(final JMethod method) {
        return method.isNative() || method.getDeclaringClass().isPhantom()
                ? method.getIR()
                : World.get().getIRBuilder().buildIR(method);
    }

    /** A field of a class that has no file is made when a body names it, so it is found by its name. */
    private int number(final JField field) {
        final Integer number = this.fields.get(bytes(RawFacts2.key(field)));
        if (number == null) {
            throw new IllegalStateException("the graph has no number for the field " + RawFacts2.key(field));
        }
        return number;
    }

    /** A text with one character for each byte it has in a file. */
    private static String bytes(final String text) {
        return new String(RawFacts2.utf8(text), StandardCharsets.ISO_8859_1);
    }
}
