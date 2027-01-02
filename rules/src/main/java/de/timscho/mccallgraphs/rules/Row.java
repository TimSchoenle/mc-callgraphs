package de.timscho.mccallgraphs.rules;

import java.util.Arrays;
import java.util.List;

/** A statement of a stored method body, in its cells. A variable is named by its number, as it stands there. */
final class Row {
    /** No variable. */
    static final String NONE = "-1";

    private final String[] cells;

    private Row(final String... cells) {
        this.cells = cells;
    }

    static Row of(final String text) {
        return new Row(text.split(" ", -1));
    }

    /** What the statement is, by the first letter of its row. */
    char kind() {
        return this.cells[0].isEmpty() ? 0 : this.cells[0].charAt(0);
    }

    boolean is(final String kinds) {
        return kinds.indexOf(this.kind()) >= 0;
    }

    int size() {
        return this.cells.length;
    }

    String cell(final int place) {
        return this.cells[place];
    }

    int number(final int place) {
        return Integer.parseInt(this.cells[place]);
    }

    String last() {
        return this.cells[this.cells.length - 1];
    }

    List<String> from(final int place) {
        return List.of(this.cells).subList(place, this.cells.length);
    }

    /** The place in the method, {@code <statement>@<offset in the class file>}. */
    String place() {
        return this.cells[1];
    }

    int statement() {
        final int end = this.cells[1].indexOf('@');
        return Integer.parseInt(end < 0 ? this.cells[1] : this.cells[1].substring(0, end));
    }

    /** The variable the statement writes; an empty text if it writes none. */
    String result() {
        final int place = switch (this.kind()) {
            case 'L' -> 5;
            case 'B' -> 4;
            case 'N', 'V', 'Y', 'C', '=', 'K', 'Q', 'O', 'I' -> 3;
            default -> this.cells.length;
        };
        return place < this.cells.length ? this.cells[place] : "";
    }

    boolean isCall() {
        return this.kind() == 'I';
    }

    /** Whether the JVM links the call when it first runs, as it does for a lambda. */
    boolean isDynamic() {
        return this.isCall() && this.cells[6].equals("dynamic");
    }

    /** The variables in the list of a call or of a new array. */
    List<String> arguments() {
        return list(this.cells[5]);
    }

    /** The called method {@code a/b/C#m} of a call that is not dynamic. */
    String called() {
        return this.cells[6].replace('.', '/');
    }

    /** The called method with its descriptor; of a function what it stands for, an empty text if that is no method. */
    String target() {
        if (!this.isDynamic()) {
            return this.called() + this.cells[7];
        }
        for (final String cell : this.cells) {
            if (cell.startsWith("handle:REF_")) {
                return cell.split(":", 3)[2];
            }
        }
        return "";
    }

    /** Whether the function of a dynamic call is a static method. */
    boolean isOfStatic() {
        return Arrays.stream(this.cells).anyMatch(cell -> cell.startsWith("handle:REF_invokeStatic"));
    }

    /** How the call finds its method: static, special or by the class of the object. */
    String dispatch() {
        return this.cells.length > 8 ? this.cells[8] : "dispatch";
    }

    boolean isNull() {
        return this.kind() == 'V' && this.cells[4].equals("null");
    }

    boolean isText() {
        return this.kind() == 'V' && this.cells[4].startsWith("\"");
    }

    /** The same statement as if nothing took its result. */
    Row withoutResult() {
        final String[] changed = this.cells.clone();
        changed[3] = NONE;
        return new Row(changed);
    }

    /** The cells between commas, in brackets or not. */
    static List<String> list(final String cell) {
        final boolean isInBrackets = cell.startsWith("[") && cell.endsWith("]");
        final String inside = isInBrackets ? cell.substring(1, cell.length() - 1) : cell;
        return inside.isEmpty() ? List.of() : List.of(inside.split(",", -1));
    }
}
