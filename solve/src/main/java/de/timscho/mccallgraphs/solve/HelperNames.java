package de.timscho.mccallgraphs.solve;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;

/**
 * The names of the variables that plug-ins add to a method, in a form whose order is that of their places.
 *
 * <p>Such a name ends in a number, mostly of a counter that runs on through the whole solve. A plug-in adds the
 * variables of a method statement by statement, so within a method a later place has the larger number, whatever the
 * counter was before. As texts the numbers do not keep that order: 102 stands before 99, but 105 behind 102. So the
 * order of two variables of a method would depend on how many the methods before it had, and that follows the order of
 * the work.
 */
final class HelperNames {

    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,10}$");

    private HelperNames() {}

    /** The name of a variable, with the same number of digits for every number a plug-in gave. */
    static String sortable(final Var variable) {
        return variable.getIndex() < 0 ? sortable(variable.getName()) : variable.getName();
    }

    /** A name with its last number in ten digits. */
    static String sortable(final String name) {
        final Matcher number = NUMBER.matcher(name);
        return number.find()
                ? name.substring(0, number.start())
                        + "0".repeat(10 - number.group().length())
                        + number.group()
                : name;
    }

    /** The text of a call, with the names of the added variables it uses as {@link #sortable(Var)} gives them. */
    static String sortable(final Invoke call) {
        String text = call.toString();
        for (final Var variable : Stream.concat(call.getDef().stream(), call.getUses().stream())
                .filter(Var.class::isInstance)
                .map(Var.class::cast)
                .filter(one -> one.getIndex() < 0)
                .distinct()
                .toList()) {
            text = text.replaceAll(
                    Pattern.quote(variable.getName()) + "(?![0-9])", Matcher.quoteReplacement(sortable(variable)));
        }
        return text;
    }
}
