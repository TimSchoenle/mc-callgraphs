package de.timscho.mccallgraphs.solve.start;

import java.util.List;
import java.util.Locale;

/**
 * A change of the common settings.
 *
 * @param action what is done
 * @param key the option, the plug-in, the file or the entry method
 * @param value the new value; empty for actions that need none
 * @param reason why, in plain words
 */
record Setting(Action action, String key, String value, String reason) {

    /** The number of columns of its row. */
    static final int COLUMNS = 4;

    /** What a row does. */
    enum Action {
        /** The main class is another one. */
        MAIN,
        /** An option has another value. */
        SET,
        /** An option is not given at all: some know no value for "off". */
        DROP_OPTION,
        /** A plug-in does not run. */
        DROP_PLUGIN,
        /** A file with a method of the game is empty. */
        EMPTY,
        /** One more method is entered. */
        ENTRY
    }

    static Setting of(final List<String> row) throws RefusedException {
        final String word = row.get(0).replace('-', '_').toUpperCase(Locale.ROOT);
        for (final Action action : Action.values()) {
            if (action.name().equals(word)) {
                if (row.get(1).isEmpty() || row.get(3).isBlank()) {
                    throw new RefusedException(
                            Fault.Kind.SETTING, "a setting without a key or a reason: " + String.join(" ", row));
                }
                return new Setting(action, row.get(1), row.get(2), row.get(3));
            }
        }
        throw new RefusedException(Fault.Kind.SETTING, "an unknown action: " + String.join(" ", row));
    }
}
