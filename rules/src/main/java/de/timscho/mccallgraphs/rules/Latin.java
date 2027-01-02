package de.timscho.mccallgraphs.rules;

import java.nio.charset.StandardCharsets;

/** Texts with one char for each byte of their UTF-8 form, as the rows of a result are held in memory. */
final class Latin {

    private Latin() {}

    static String of(final String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }
}
