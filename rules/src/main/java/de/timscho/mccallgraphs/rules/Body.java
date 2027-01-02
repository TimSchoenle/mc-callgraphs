package de.timscho.mccallgraphs.rules;

import java.util.ArrayList;
import java.util.List;

/**
 * A stored method body.
 *
 * @param key {@code a/b/C#m(I)V}
 * @param isStatic whether the method belongs to no object
 * @param self the variable of the object it belongs to, {@link Row#NONE} if it is static
 * @param parameters the variables of its parameters
 * @param returns the variables it gives back
 * @param numbers the variables of a primitive type, each with the letter of the type behind it
 * @param rows its statements and its handlers
 */
record Body(
        String key,
        boolean isStatic,
        String self,
        List<String> parameters,
        List<String> returns,
        List<String> numbers,
        List<Row> rows) {

    static Body of(final String text) {
        final String[] lines = text.split("\n", -1);
        final Row head = Row.of(lines[0]);
        final List<Row> rows = new ArrayList<>(lines.length);
        for (int i = 1; i < lines.length; i++) {
            rows.add(Row.of(lines[i]));
        }
        return new Body(
                head.cell(1),
                head.cell(2).startsWith("s"),
                named(head, "this="),
                Row.list(named(head, "params=")),
                Row.list(named(head, "returns=")),
                Row.list(named(head, "numbers=")),
                rows);
    }

    private static String named(final Row head, final String name) {
        for (final String cell : head.from(2)) {
            if (cell.startsWith(name)) {
                return cell.substring(name.length());
            }
        }
        return "";
    }

    String owner() {
        return this.key.substring(0, this.key.indexOf('#'));
    }

    /** The method without its descriptor. */
    String name() {
        return this.key.substring(0, this.key.indexOf('('));
    }

    String descriptor() {
        return this.key.substring(this.key.indexOf('('));
    }

    /** The statements that write this variable. */
    List<Row> made(final String variable) {
        return this.rows.stream().filter(row -> row.result().equals(variable)).toList();
    }

    List<Row> calls() {
        return this.rows.stream().filter(Row::isCall).toList();
    }
}
