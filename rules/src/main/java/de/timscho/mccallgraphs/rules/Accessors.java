package de.timscho.mccallgraphs.rules;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which targets of Gson's reflective call of an accessor stay possible, once the records it can be given are known. The
 * solver has three kinds of targets there: Method#invoke, which the code calls; the accessors of records, which it runs;
 * and the boxing of their answer, as Method#invoke answers an object.
 */
final class Accessors {
    private static final String INVOKE =
            "java/lang/reflect/Method#invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;";
    private static final Pattern BOXING =
            Pattern.compile("java/lang/(Boolean|Byte|Character|Double|Float|Integer|Long|Short)"
                    + "#valueOf\\(([ZBCDFIJS])\\)Ljava/lang/\\1;");
    private static final Pattern ACCESSOR = Pattern.compile("([^#]+)#[^(#]+\\(\\)(.+)");

    private Accessors() {}

    /** The targets that stay. One of no known kind is refused: nothing may be ruled out then. */
    static Set<String> staying(final Set<String> targets, final Set<String> records) throws StandsDownException {
        final Map<String, String> boxings = new HashMap<>();
        final Set<String> stay = new HashSet<>();
        final Set<String> answers = new HashSet<>();
        for (final String target : targets) {
            final Matcher boxing = BOXING.matcher(target);
            final Matcher accessor = ACCESSOR.matcher(target);
            if (boxing.matches()) {
                boxings.put(target, boxing.group(2));
            } else if (target.equals(INVOKE)) {
                stay.add(target);
            } else if (!accessor.matches()) {
                throw new StandsDownException("the call runs something of no known kind: " + target);
            } else if (records.contains(accessor.group(1))) {
                stay.add(target);
                answers.add(accessor.group(2));
            }
        }
        boxings.forEach((target, letter) -> {
            if (answers.contains(letter)) {
                stay.add(target);
            }
        });
        return stay;
    }
}
