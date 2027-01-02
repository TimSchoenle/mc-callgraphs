package de.timscho.mccallgraphs.rules;

import java.util.List;

/**
 * What a rule says of a result.
 *
 * @param rule its name
 * @param code {@link #DONE}, {@link #NAMED} or {@link #STANDS_DOWN}
 * @param rows its rows
 * @param notes what a person may want to know of how it came to them; they can hold names of the program
 */
public record RuleAnswer(String rule, int code, List<String> rows, List<String> notes) {
    /** All is answered. */
    public static final int DONE = 0;

    /** All is answered, and the notes name something a person should look at. */
    public static final int NAMED = 3;

    /** The result has something the rule does not understand, so it marks nothing. Its only row says why. */
    public static final int STANDS_DOWN = 4;

    /** Copies the lists. */
    public RuleAnswer {
        rows = List.copyOf(rows);
        notes = List.copyOf(notes);
    }
}
