package de.timscho.mccallgraphs.packer;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The three ways a string constant stands between quotes in a stored graph. Each is a fixed rule that can be read back
 * to the constant itself, so a quote or a backslash inside a constant puts nothing out of step.
 *
 * <p>Texts are held with one char for each byte of their UTF-8 form, as the rows are. Half of a surrogate pair has no
 * bytes; it stays one char above {@code 0xd7ff} and is written as a backslash, {@code u} and four digits.
 */
enum TextForm {
    /** A constant as an object: first the solver's text of a literal, then the escapes of a row. */
    LITERAL('q', Escapes.LITERAL, Escapes.ROW),
    /** A value of an annotation: its own quotes stay as they are. */
    VALUE('a', "", Escapes.ROW),
    /** A constant in a method body: a blank is written as two signs. */
    BODY('b', "", Escapes.BODY);

    private final char mark;
    private final String first;
    private final String last;

    TextForm(final char mark, final String first, final String last) {
        this.mark = mark;
        this.first = first;
        this.last = last;
    }

    /** The letter of this form behind a number. */
    char mark() {
        return this.mark;
    }

    /** The constant as it stands between the quotes. */
    String written(final String constant) {
        return escape(escape(constant, this.first), this.last);
    }

    /** The constant that was written so, or null if nothing is written so. */
    @Nullable
    String read(final String written) {
        final String half = plain(written, this.last);
        final String text = half == null ? null : plain(half, this.first);
        return text != null && this.written(text).equals(written) ? text : null;
    }

    private static String escape(final String text, final String table) {
        int first = 0;
        while (first < text.length() && !isEscaped(text.charAt(first), table)) {
            first++;
        }
        if (first == text.length()) {
            return text;
        }
        final StringBuilder made = new StringBuilder(text.length() + 16).append(text, 0, first);
        for (int i = first; i < text.length(); i++) {
            final char sign = text.charAt(i);
            if (isHalf(sign, table)) {
                made.append(String.format(Locale.ROOT, "\\u%04x", (int) sign));
            } else if (isEscaped(sign, table)) {
                made.append('\\').append(table.charAt(table.indexOf(sign) + 1));
            } else {
                made.append(sign);
            }
        }
        return made.toString();
    }

    private static boolean isEscaped(final char sign, final String table) {
        if (sign > 0xff) {
            return isHalf(sign, table);
        }
        // the signs to be escaped stand at the even places, and none of them is also the letter of another one
        final int at = table.indexOf(sign);
        return at >= 0 && at % 2 == 0;
    }

    /** Half of a surrogate pair is written by the last step, which writes the row. */
    private static boolean isHalf(final char sign, final String table) {
        return sign > 0xff && table.startsWith(Escapes.ROW);
    }

    private static @Nullable String plain(final String text, final String table) {
        if (table.isEmpty() || text.indexOf('\\') < 0) {
            return text;
        }
        final StringBuilder made = new StringBuilder(text.length());
        int at = 0;
        while (at < text.length()) {
            if (text.charAt(at) != '\\') {
                made.append(text.charAt(at++));
                continue;
            }
            final int used = unescape(text, at + 1, table, made);
            if (used == 0) {
                return null;
            }
            at += used + 1;
        }
        return made.toString();
    }

    /** Adds the sign that stands behind a backslash; gives the number of chars it took, 0 if there is no such sign. */
    private static int unescape(final String text, final int at, final String table, final StringBuilder made) {
        if (text.startsWith("u", at) && at + 5 <= text.length() && table.startsWith(Escapes.ROW)) {
            final int half = hexadecimal(text, at + 1);
            if (half >= 0) {
                made.append((char) half);
                return 5;
            }
            return 0;
        }
        for (int i = 1; at < text.length() && i < table.length(); i += 2) {
            if (table.charAt(i) == text.charAt(at)) {
                made.append(table.charAt(i - 1));
                return 1;
            }
        }
        return 0;
    }

    /** The number of four hexadecimal digits, or -1. */
    private static int hexadecimal(final String text, final int from) {
        int value = 0;
        for (int i = from; i < from + 4; i++) {
            final int digit = Character.digit(text.charAt(i), 16);
            if (digit < 0) {
                return -1;
            }
            value = value * 16 + digit;
        }
        return value;
    }

    /** Pairs of a sign and the letter it gets behind a backslash. */
    private static final class Escapes {
        private static final String ROW = "\\\\\tt\nn\rr||";
        private static final String LITERAL = "\\\\\"\"\bb\tt\nn\ff\rr";
        private static final String BODY = ROW + " _\0" + "0";

        private Escapes() {}
    }
}
