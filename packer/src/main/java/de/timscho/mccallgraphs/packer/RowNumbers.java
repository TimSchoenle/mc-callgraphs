package de.timscho.mccallgraphs.packer;

import de.timscho.mccallgraphs.checks.OwnWords;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Writes the rows of a stored graph with a number for every name and text. What has no number and is no word of our own
 * is a leftover: it is counted, and a file with one is never published.
 */
final class RowNumbers {
    /** Stands before a string constant that is an object. */
    private static final String CONSTANT = "constant java.lang.String ";

    /** No constant of a class file is longer. */
    private static final int LONGEST_TEXT = 200_000;

    private static final int LONGEST_SIGNATURE = 4000;
    /** Our package stays as it is, but only as a whole. */
    private static final String PACKAGE = OwnWords.PACKAGE + ".";

    private static final String POINT = "_002e";
    private static final String DOLLAR = "_0024";

    /** Names with a number that the solver gives: a variable, a parameter, a line, a constant, and a number with its type. */
    private static final Pattern NUMBERED = Pattern.compile("[vmL][0-9]+|c[0-9]{1,6}|ci[0-9]+|[0-9]+[BCDFIJSZ]");

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SUM = Pattern.compile("[0-9a-f]{16}");
    private static final Pattern SHORT_SUM = Pattern.compile("[1-9a-f][0-9a-f]{7,14}");

    private final List<String> classNames;
    private final Map<String, Integer> classes;
    private final Map<String, String> members;
    private final Map<String, String> signatures;
    private final Map<String, Integer> texts;
    private final Map<String, Integer> words;
    private final Set<String> own;
    private final Digests digests;
    private final Map<String, Integer> leftovers = new HashMap<>();
    private boolean isBody;

    RowNumbers(final JarNames names, final Set<String> own, final Digests digests) {
        this.classNames = names.classes();
        this.classes = places(names.classes());
        this.members = marks(names.fields(), Mark.FIELD, names.methods(), Mark.METHOD);
        this.signatures =
                marks(names.fieldSignatures(), Mark.FIELD_SIGNATURE, names.methodSignatures(), Mark.METHOD_SIGNATURE);
        this.texts = places(names.texts());
        this.words = places(names.words());
        this.own = Set.copyOf(own);
        this.digests = digests;
    }

    private static Map<String, Integer> places(final List<String> names) {
        final Map<String, Integer> places = HashMap.newHashMap(names.size());
        for (int i = 0; i < names.size(); i++) {
            places.putIfAbsent(names.get(i), i);
        }
        return places;
    }

    private static Map<String, String> marks(
            final List<String> first, final Mark ofFirst, final List<String> second, final Mark ofSecond) {
        final Map<String, String> marks = HashMap.newHashMap(first.size() + second.size());
        for (int i = 0; i < first.size(); i++) {
            marks.putIfAbsent(first.get(i), ofFirst.of(i));
        }
        for (int i = 0; i < second.size(); i++) {
            marks.putIfAbsent(second.get(i), ofSecond.of(i));
        }
        return marks;
    }

    /** Whether the next rows are method bodies, in which a text is written in a form of its own. */
    void body(final boolean isRowOfBody) {
        this.isBody = isRowOfBody;
    }

    /** What was left over so far, with its count. It may hold names: never for a log. */
    Map<String, Integer> leftovers() {
        return Map.copyOf(this.leftovers);
    }

    /** The row with its numbers. */
    String write(final String row) {
        final StringBuilder out = new StringBuilder(row.length());
        int at = 0;
        while (at < row.length()) {
            at = switch (row.charAt(at)) {
                case '"' -> this.text(row, at, out);
                case '<' -> this.signature(row, at, out);
                default -> Latin.isWord(row.charAt(at)) ? this.run(row, at, out) : this.sign(row, at, out);
            };
        }
        return out.toString();
    }

    private int sign(final String row, final int at, final StringBuilder out) {
        final char sign = row.charAt(at);
        if ((sign < ' ' && sign != '\t') || sign == 127) {
            this.leftOver("(a control sign outside a text)");
        }
        out.append(sign);
        return at + 1;
    }

    private void leftOver(final String what) {
        this.leftovers.merge(what, 1, Integer::sum);
    }

    // texts

    private int text(final String row, final int open, final StringBuilder out) {
        final TextForm form = this.form(row, open);
        final int close = switch (form) {
            case BODY -> bodyEnd(row, open);
            case LITERAL -> literalEnd(row, open);
            case VALUE -> this.valueEnd(row, open);
        };
        final Integer number = close < 0 ? null : this.textNumber(row, open, close, form);
        if (number == null) {
            this.leftOver("(a text that is no constant of the jars, or whose end is not clear)");
            return row.length();
        }
        out.append(Mark.SIGN).append(number.intValue()).append(form.mark());
        return close + 1;
    }

    private TextForm form(final String row, final int open) {
        if (this.isBody) {
            return TextForm.BODY;
        }
        return row.startsWith(CONSTANT, open - CONSTANT.length()) ? TextForm.LITERAL : TextForm.VALUE;
    }

    private @Nullable Integer textNumber(final String row, final int open, final int close, final TextForm form) {
        final String constant = form.read(row.substring(open + 1, close));
        return constant == null ? null : this.texts.get(constant);
    }

    /** A blank in such a text is written as two signs, so the text goes up to the next blank. */
    private static int bodyEnd(final String row, final int open) {
        final int blank = row.indexOf(' ', open);
        final int last = (blank < 0 ? row.length() : blank) - 1;
        return last > open && row.charAt(last) == '"' ? last : -1;
    }

    /** A quote inside such a text stands behind an odd number of backslashes, each of them written twice. */
    private static int literalEnd(final String row, final int open) {
        int close = row.indexOf('"', open + 1);
        while (close > 0) {
            int slashes = 0;
            while (row.charAt(close - 1 - slashes) == '\\') {
                slashes++;
            }
            if (slashes % 4 == 0) {
                return close;
            }
            close = row.indexOf('"', close + 1);
        }
        return -1;
    }

    /** Such a text keeps its quotes, so its end counts only if it is the one end that gives a constant of the jars. */
    private int valueEnd(final String row, final int open) {
        int found = -1;
        int close = row.indexOf('"', open + 1);
        while (close > 0 && close - open < LONGEST_TEXT) {
            final boolean isEnd = close + 1 == row.length() || ",})]".indexOf(row.charAt(close + 1)) >= 0;
            if (isEnd && this.textNumber(row, open, close, TextForm.VALUE) != null) {
                if (found >= 0) {
                    return -1;
                }
                found = close;
            }
            close = row.indexOf('"', close + 1);
        }
        return found;
    }

    // names

    /** A signature ends at the first, second or third closing sign, as a name or a type in it may be {@code <init>}. */
    private int signature(final String row, final int open, final StringBuilder out) {
        int close = row.indexOf('>', open);
        for (int i = 0; i < 3 && close > 0 && close - open < LONGEST_SIGNATURE; i++) {
            final String mark = this.signatures.get(row.substring(open, close + 1));
            if (mark != null) {
                out.append(mark);
                return close + 1;
            }
            close = row.indexOf('>', close + 1);
        }
        return this.sign(row, open, out);
    }

    /** Words with a slash, a point or a hyphen between them; gives the place behind what was written. */
    private int run(final String row, final int from, final StringBuilder out) {
        final int end = runEnd(row, from);
        final int name = from + this.letters(row, from, end, out);
        final String run = row.substring(name, end);
        final int slash = run.indexOf('/');
        final int point = run.indexOf('.');
        final boolean hasSlash = slash >= 0 && (point < 0 || slash < point);
        final boolean isOwner = end < row.length() && row.charAt(end) == '#';
        if (slash < 0 && point < 0) {
            final Integer type = isOwner ? this.classes.get(run) : null;
            if (type != null) {
                out.append(Mark.CLASS.of(type));
                return end;
            }
        } else {
            final int used = this.named(row, name, end, hasSlash, out);
            if (used > name) {
                return used;
            }
        }
        this.words(run, out);
        return end;
    }

    private static int runEnd(final String row, final int from) {
        int end = from;
        while (end < row.length()
                && (Latin.isWord(row.charAt(end))
                        || ("/.-".indexOf(row.charAt(end)) >= 0
                                && end + 1 < row.length()
                                && Latin.isWord(row.charAt(end + 1))))) {
            end++;
        }
        return end;
    }

    /** The letters of a descriptor before the name of a class, as in {@code IILa/b/C;}; gives their count. */
    private int letters(final String row, final int from, final int end, final StringBuilder out) {
        if (end >= row.length() || row.charAt(end) != ';') {
            return 0;
        }
        int last = from;
        while (last < end && row.charAt(last) != 'L' && Mark.LETTERS.indexOf(row.charAt(last)) >= 0) {
            last++;
        }
        if (last == end || row.charAt(last) != 'L') {
            return 0;
        }
        out.append(Mark.SIGN);
        for (int i = from; i <= last; i++) {
            out.append((char) ('0' + Mark.LETTERS.indexOf(row.charAt(i))));
        }
        out.append(Mark.LETTERS_OF_TYPES.letter());
        return last + 1 - from;
    }

    /** The longest class at the front of a run, with the member behind it if there is one; the start if there is none. */
    private int named(final String row, final int from, final int to, final boolean hasSlash, final StringBuilder out) {
        final String plain =
                hasSlash ? row.substring(from, to) : row.substring(from, to).replace('.', '/');
        int end = plain.length();
        while (end > 0) {
            final Integer type = this.classes.get(plain.substring(0, end));
            if (type != null) {
                final int member = hasSlash && from + end == to ? memberEnd(row, to) : -1;
                final String mark = member < 0 ? null : this.members.get(row.substring(from, member));
                out.append(mark != null ? mark : (hasSlash ? Mark.CLASS : Mark.DOTTED_CLASS).of(type));
                return mark != null ? member : from + end;
            }
            end = Math.max(
                    Math.max(plain.lastIndexOf('/', end - 1), plain.lastIndexOf('$', end - 1)),
                    plain.lastIndexOf('.', end - 1));
        }
        return from;
    }

    /** The end of {@code #name} and its descriptor, or -1. */
    private static int memberEnd(final String row, final int from) {
        if (from >= row.length() || row.charAt(from) != '#') {
            return -1;
        }
        int at = from + 1;
        while (at < row.length() && (Latin.isWord(row.charAt(at)) || "<>-".indexOf(row.charAt(at)) >= 0)) {
            at++;
        }
        if (at == row.length() || "(:".indexOf(row.charAt(at)) < 0) {
            return -1;
        }
        final int last = row.charAt(at) == '(' ? row.indexOf(')', at) : at;
        return last < 0 ? -1 : typeEnd(row, last + 1);
    }

    private static int typeEnd(final String row, final int from) {
        int at = from;
        while (at < row.length() && row.charAt(at) == '[') {
            at++;
        }
        if (at >= row.length()) {
            return -1;
        }
        final int last = row.charAt(at) == 'L' ? row.indexOf(';', at) : at;
        return last < 0 ? -1 : last + 1;
    }

    private void words(final String run, final StringBuilder out) {
        int at = 0;
        while (at < run.length()) {
            if (run.startsWith(PACKAGE, at)) {
                out.append(PACKAGE);
                at += PACKAGE.length();
                continue;
            }
            final int end = Latin.wordEnd(run, at);
            if (end == at) {
                out.append(run.charAt(at++));
                continue;
            }
            final String word = run.substring(at, end);
            if (word.contains(POINT)) {
                this.made(word, out);
            } else {
                this.word(word, out);
            }
            at = end;
        }
    }

    /** A word as its number, one of our own as it is; else the same for its parts between {@code _} and {@code $}. */
    private void word(final String word, final StringBuilder out) {
        final Integer number = this.words.get(word);
        if (number != null) {
            out.append(Mark.WORD.of(number));
        } else if (Latin.isNumber(word)
                || this.own.contains(word)
                || NUMBERED.matcher(word).matches()) {
            out.append(word);
        } else if (SHA_256.matcher(word).matches()) {
            out.append(Mark.DIGEST.of(this.digests.number(word)));
        } else if (SUM.matcher(word).matches()) {
            out.append(Mark.SIGN)
                    .append(Long.toUnsignedString(Long.parseUnsignedLong(word, 16)))
                    .append(Mark.SUM.letter());
        } else if (SHORT_SUM.matcher(word).matches()) {
            out.append(Mark.SIGN).append(Long.parseLong(word, 16)).append(Mark.SHORT_SUM.letter());
        } else if (word.indexOf('_') < 0 && word.indexOf('$') < 0) {
            this.leftOver(word);
        } else {
            this.parts(word, out);
        }
    }

    private void parts(final String word, final StringBuilder out) {
        int from = 0;
        for (int i = 0; i <= word.length(); i++) {
            if (i == word.length() || word.charAt(i) == '_' || word.charAt(i) == '$') {
                if (i > from) {
                    this.word(word.substring(from, i), out);
                }
                if (i < word.length()) {
                    out.append(word.charAt(i));
                }
                from = i + 1;
            }
        }
    }

    // classes the solver made: a$b with every sign of b that is no letter or digit as _ and four digits

    private void made(final String word, final StringBuilder out) {
        final int start = word.indexOf('$') + 1;
        if (start > 0) {
            this.parts(word.substring(0, start), out);
        }
        int at = start;
        while (at < word.length()) {
            if (isCode(word, at)) {
                out.append(Mark.ESCAPED_SIGN.of(Integer.parseInt(word.substring(at + 1, at + 5), 16)));
                at += 5;
            } else {
                at = this.madePart(word, at, out);
            }
        }
    }

    private int madePart(final String word, final int from, final StringBuilder out) {
        int end = from;
        while (end < word.length()
                && (!isCode(word, end) || word.startsWith(POINT, end) || word.startsWith(DOLLAR, end))) {
            end += isCode(word, end) ? 5 : 1;
        }
        final String part = word.substring(from, end);
        final Integer type = this.classes.get(part.replace(POINT, "/").replace(DOLLAR, "$"));
        if (type != null && escaped(this.classNames.get(type)).equals(part)) {
            out.append(Mark.ESCAPED_CLASS.of(type));
            return end;
        }
        end = from + 1;
        while (end < word.length() && !isCode(word, end)) {
            end++;
        }
        this.word(word.substring(from, end), out);
        return end;
    }

    private static boolean isCode(final String word, final int at) {
        return word.startsWith("_00", at)
                && at + 5 <= word.length()
                && "0123456789abcdef".indexOf(word.charAt(at + 3)) >= 0
                && "0123456789abcdef".indexOf(word.charAt(at + 4)) >= 0;
    }

    /** The name of a class as it stands inside the name of a class the solver made. */
    static String escaped(final String type) {
        return type.replace("/", POINT).replace("$", DOLLAR);
    }
}
