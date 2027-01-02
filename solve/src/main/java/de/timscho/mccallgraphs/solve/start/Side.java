package de.timscho.mccallgraphs.solve.start;

import java.util.Locale;

/** Which of the game's two programs is analysed. */
enum Side {
    CLIENT,
    SERVER;

    /** The word for this side in the files and on the command line. */
    String word() {
        return this.name().toLowerCase(Locale.ROOT);
    }

    /** Whether a row of this side's column belongs to this side. */
    boolean has(final String word) {
        return word.equals("both") || word.equals(this.word());
    }

    static Side of(final String word) throws RefusedException {
        for (final Side side : values()) {
            if (side.word().equals(word)) {
                return side;
            }
        }
        throw new RefusedException(Fault.Kind.USE, "no side of the game: " + word);
    }
}
