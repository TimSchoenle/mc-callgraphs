package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Says where a broken analysis broke off, for the public log: the class of the last exception in its log, and the first place
 * of our own code in its trace.
 *
 * <p>The log of a run names parts of the game, and a line of it may only look like an exception. So a name is said only if it
 * is the name of a class of Java, of Tai-e or of this program that really exists, and a message is never said.
 */
final class BreakOff {

    private static final Pattern EXCEPTION = Pattern.compile(
            "(?:Exception in thread \"[^\"]*\" |Caused by: )?((?:\\w+\\.)+[\\w$]*(?:Exception|Error))(?::.*)?");
    private static final Pattern PLACE =
            Pattern.compile("\\s+at (?:[\\w.@-]*/)*([\\w.$]+)\\.([\\w$<>]+)\\(\\w+\\.java:(\\d{1,6})\\)");
    private static final List<String> OURS = List.of("pascal.taie.", "de.timscho.mccallgraphs.");
    private static final List<String> JAVA = List.of("java.", "javax.", "jdk.");

    private String exception = "";
    private String place = "";

    private BreakOff() {}

    /** One line about the log of a run that did not end well. */
    static String in(final Path log) throws IOException {
        final BreakOff found = new BreakOff();
        try (Stream<String> lines = Files.lines(log, StandardCharsets.UTF_8)) {
            lines.forEach(found::take);
        }
        return found.exception.isEmpty()
                ? "no exception in its log"
                : "the last exception in its log: " + found.exception + found.place;
    }

    private void take(final String line) {
        final Matcher thrown = EXCEPTION.matcher(line);
        if (thrown.matches()) {
            this.exception = existing(JAVA, thrown.group(1))
                    .or(() -> existing(OURS, thrown.group(1)))
                    .filter(Throwable.class::isAssignableFrom)
                    .map(Class::getName)
                    .orElse("one whose name is not shown");
            this.place = "";
            return;
        }
        final Matcher at = PLACE.matcher(line);
        if (this.place.isEmpty() && at.matches() && isOurs(at.group(1), at.group(2))) {
            this.place = ", from " + at.group(1) + "." + at.group(2) + ", line " + at.group(3);
        }
    }

    private static boolean isOurs(final String type, final String method) {
        return existing(OURS, type)
                .filter(found -> method.equals("<init>")
                        || method.equals("<clinit>")
                        || Arrays.stream(found.getDeclaredMethods())
                                .map(Method::getName)
                                .anyMatch(method::equals))
                .isPresent();
    }

    private static Optional<Class<?>> existing(final List<String> beginnings, final String name) {
        if (beginnings.stream().noneMatch(name::startsWith)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Class.forName(name, false, BreakOff.class.getClassLoader()));
        } catch (final ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }
}
