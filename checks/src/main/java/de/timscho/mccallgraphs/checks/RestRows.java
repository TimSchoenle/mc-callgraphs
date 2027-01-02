package de.timscho.mccallgraphs.checks;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for a method body that stands in a pinned file among the bodies that are published. The row that begins a body
 * has the method as its second cell; no other row has a method alone there.
 */
final class RestRows {
    private static final Pattern HEAD =
            Pattern.compile("^[^ \n]* " + WordCheck.MARK + "([0-9]+)m(?=[ \n]|\\z)", Pattern.MULTILINE);

    /** No number of a method has more digits. */
    private static final int LONGEST_NUMBER = 9;

    private RestRows() {}

    /** Refuses each body that a pinned file has, and a number that is none of a method. */
    static void look(final byte[] rows, final PinnedBodies.Numbered bodies, final WordCheck check) {
        final Matcher head = HEAD.matcher(new String(rows, StandardCharsets.ISO_8859_1));
        while (head.find()) {
            final String number = head.group(1);
            if (number.length() > LONGEST_NUMBER
                    || Integer.parseInt(number) >= bodies.count()
                    || bodies.withCode().get(Integer.parseInt(number))) {
                check.refuse("(the body of a method that has it in a pinned file)");
            }
        }
    }
}
