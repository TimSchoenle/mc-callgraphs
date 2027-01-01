package de.timscho.mccallgraphs.packer;

import java.nio.charset.StandardCharsets;

/** Texts with one char for each byte of their UTF-8 form, as the rows of a stored graph are held in memory. */
final class Latin {

    private Latin() {}

    /** The text in that form. Half of a surrogate pair, which has no bytes, stays as it is. */
    static String of(final String text) {
        int first = 0;
        while (first < text.length() && text.charAt(first) < 128) {
            first++;
        }
        if (first == text.length()) {
            return text;
        }
        final StringBuilder made = new StringBuilder(text.length() + 16).append(text, 0, first);
        int at = first;
        while (at < text.length()) {
            final int sign = text.codePointAt(at);
            if (sign >= Character.MIN_SURROGATE && sign <= Character.MAX_SURROGATE) {
                made.append((char) sign);
            } else {
                made.append(new String(
                        Character.toString(sign).getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1));
            }
            at += Character.charCount(sign);
        }
        return made.toString();
    }

    /** Whether the sign can be part of a name. Each byte of a sign beyond ASCII can. */
    static boolean isWord(final char sign) {
        return (sign >= 'a' && sign <= 'z')
                || (sign >= 'A' && sign <= 'Z')
                || isDigit(sign)
                || sign == '_'
                || sign == '$'
                || sign >= 128;
    }

    static boolean isDigit(final char sign) {
        return sign >= '0' && sign <= '9';
    }

    /** The place behind the word that begins at a place; the place itself if none does. */
    static int wordEnd(final String row, final int from) {
        int at = from;
        while (at < row.length() && isWord(row.charAt(at))) {
            at++;
        }
        return at;
    }

    static boolean isNumber(final String word) {
        for (int i = 0; i < word.length(); i++) {
            if (!isDigit(word.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
