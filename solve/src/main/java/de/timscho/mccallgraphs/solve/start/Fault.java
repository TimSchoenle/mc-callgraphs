package de.timscho.mccallgraphs.solve.start;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * One thing that is not as it must be.
 *
 * @param kind what sort of thing, in words that everybody may read
 * @param text what exactly; it may name parts of the game, so it belongs into a file and not on the console
 */
record Fault(Kind kind, String text) {

    /** The sorts of faults. Their words are all that a public log says about a fault, so none may come from outside. */
    enum Kind {
        USE("the command is used wrongly"),
        ENVIRONMENT("this computer's settings would change the analysis"),
        DOWNLOAD("a download failed"),
        DISK("a file cannot be read or written"),
        GAME_FILE("a file of the game is not as expected"),
        TABLE("a table of this repository has a wrong row"),
        SETTING("a setting of the analysis is wrong"),
        LIST_CHECKSUM("a list has another checksum than noted"),
        LIST_CLASS("a list names a class that this version does not have"),
        LIST_EMPTY("a list has no line that fits this version"),
        NOTE_UNKNOWN("a note about a library is of an unknown kind"),
        NOTE_MISSING("a library has no note or no line in it"),
        NOTE_CHECKSUM("a library has another checksum than noted"),
        NOTE_ACCEPTANCE("a note about a library is not accepted"),
        NOTE_GROUND("the program does something a note about a library rules out"),
        SOLVER("the solver or its Java is not the right one"),
        RECIPE("something differs from the recipe"),
        ANALYSIS("the analysis ended badly"),
        RESULT("the result is not complete or not as written");

        private final String words;

        Kind(final String words) {
            this.words = words;
        }

        String words() {
            return this.words;
        }
    }

    /** How many faults there are of each kind, for everybody to read: one line per kind, in the order of the kinds. */
    static List<String> counts(final List<Fault> faults) {
        return Arrays.stream(Kind.values())
                .map(kind -> faults.stream()
                        .filter(fault -> fault.kind() == kind)
                        .collect(Collectors.collectingAndThen(
                                Collectors.counting(), count -> count == 0 ? "" : count + " x " + kind.words())))
                .filter(line -> !line.isEmpty())
                .toList();
    }
}
