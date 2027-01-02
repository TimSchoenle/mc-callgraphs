package de.timscho.mccallgraphs.packer;

import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Writes the names and texts back into the rows of a published graph: the other way of {@link RowNumbers}. */
final class RowNames {
    private final JarNames names;
    private final List<String> digests;

    RowNames(final JarNames names, final Digests digests) {
        this.names = names;
        this.digests = digests.all();
    }

    /** The row with its names. A short row of many marks can stand for a huge one, so its length is asked on the way. */
    String read(final String row) throws PackException {
        int mark = row.indexOf(Mark.SIGN);
        if (mark < 0) {
            return row;
        }
        final StringBuilder out = new StringBuilder(row.length() * 2);
        int at = 0;
        while (mark >= 0) {
            out.append(row, at, mark);
            int end = mark + 1;
            while (end < row.length() && Latin.isDigit(row.charAt(end))) {
                end++;
            }
            final Mark kind = end < row.length() ? Mark.ofLetter(row.charAt(end)) : null;
            out.append(this.name(kind, row.substring(mark + 1, end)));
            if (out.length() > Limit.ROW) {
                throw new PackException(PackException.Code.CONTENT_DIFFERS, "a row with its names is longer than any");
            }
            at = end + 1;
            mark = row.indexOf(Mark.SIGN, at);
        }
        return out.append(row, at, row.length()).toString();
    }

    private String name(final @Nullable Mark kind, final String digits) throws PackException {
        if (kind == null) {
            throw new PackException(PackException.Code.BAD_NUMBER, "a mark without a number or of no known kind");
        }
        try {
            return switch (kind) {
                case LETTERS_OF_TYPES -> letters(digits);
                case SUM -> String.format(Locale.ROOT, "%016x", Long.parseUnsignedLong(digits));
                case SHORT_SUM -> Long.toHexString(Long.parseLong(digits));
                case ESCAPED_SIGN -> String.format(Locale.ROOT, "_%04x", Integer.parseInt(digits));
                default -> this.listed(kind, Integer.parseInt(digits));
            };
        } catch (final NumberFormatException | IndexOutOfBoundsException e) {
            throw new PackException(
                    PackException.Code.BAD_NUMBER, "a number of the kind " + kind + " points to nothing", e);
        }
    }

    private String listed(final Mark kind, final int number) {
        return switch (kind) {
            case CLASS -> this.names.classes().get(number);
            case DOTTED_CLASS -> this.names.classes().get(number).replace('/', '.');
            case ESCAPED_CLASS -> RowNumbers.escaped(this.names.classes().get(number));
            case METHOD -> this.names.methods().get(number);
            case FIELD -> this.names.fields().get(number);
            case METHOD_SIGNATURE -> this.names.methodSignatures().get(number);
            case FIELD_SIGNATURE -> this.names.fieldSignatures().get(number);
            case LITERAL -> this.text(TextForm.LITERAL, number);
            case VALUE -> this.text(TextForm.VALUE, number);
            case BODY -> this.text(TextForm.BODY, number);
            case WORD -> this.names.words().get(number);
            case DIGEST -> this.digests.get(number);
            case LETTERS_OF_TYPES, SUM, SHORT_SUM, ESCAPED_SIGN ->
                throw new IllegalStateException(kind + " stands on no list");
        };
    }

    private String text(final TextForm form, final int number) {
        return '"' + form.written(this.names.texts().get(number)) + '"';
    }

    private static String letters(final String digits) {
        final StringBuilder letters = new StringBuilder(digits.length());
        for (int i = 0; i < digits.length(); i++) {
            letters.append(Mark.LETTERS.charAt(digits.charAt(i) - '0'));
        }
        return letters.toString();
    }
}
