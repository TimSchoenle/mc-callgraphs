package de.timscho.mccallgraphs.packer;

import org.jspecify.annotations.Nullable;

/**
 * What a number in a published graph stands for: a mark is the sign {@code 0x01}, a decimal number and the letter of its
 * kind.
 */
enum Mark {
    /** A class, {@code a/b/C}. */
    CLASS('c'),
    /** A class, {@code a.b.C}. */
    DOTTED_CLASS('d'),
    /** A class inside the name of a class the solver made, {@code a_002eb_002eC}. */
    ESCAPED_CLASS('g'),
    /** A method, {@code a/b/C#m(I)V}. */
    METHOD('m'),
    /** A field, {@code a/b/C#f:I}. */
    FIELD('f'),
    /** A method, {@code <a.b.C: void m(int)>}. */
    METHOD_SIGNATURE('s'),
    /** A field, {@code <a.b.C: int f>}. */
    FIELD_SIGNATURE('t'),
    /** A text with its quotes, see {@link TextForm#LITERAL}. */
    LITERAL('q'),
    /** A text with its quotes, see {@link TextForm#VALUE}. */
    VALUE('a'),
    /** A text with its quotes, see {@link TextForm#BODY}. */
    BODY('b'),
    /** A word. */
    WORD('u'),
    /** The letters of a descriptor before the name of a class: a digit for each, see {@link #LETTERS}. */
    LETTERS_OF_TYPES('l'),
    /** One sign in the name of a class the solver made: {@code _002c}, the number being its code. */
    ESCAPED_SIGN('h'),
    /** A checksum, by its row in digests.txt. */
    DIGEST('k'),
    /** A sum of 16 hexadecimal digits, as a number. */
    SUM('j'),
    /** A sum of the flows, written without zeros in front, as a number. */
    SHORT_SUM('i');

    /** The sign in front. */
    static final char SIGN = 1;

    /** The letters of a descriptor; the place of each is its digit. */
    static final String LETTERS = "BCDFIJSZVL";

    private static final Mark[] ALL = values();

    private final char letter;

    Mark(final char letter) {
        this.letter = letter;
    }

    char letter() {
        return this.letter;
    }

    /** The kind with this letter, or null. */
    static @Nullable Mark ofLetter(final char letter) {
        for (final Mark one : ALL) {
            if (one.letter == letter) {
                return one;
            }
        }
        return null;
    }

    /** The mark of this kind for a number. */
    String of(final int number) {
        return SIGN + Integer.toString(number) + this.letter;
    }
}
