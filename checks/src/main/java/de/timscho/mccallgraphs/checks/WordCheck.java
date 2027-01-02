package de.timscho.mccallgraphs.checks;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Looks up every word of one published file. A word is good if it is a number, a number with the letter of its kind
 * right behind a mark, a word of our own, or a form with a number the solver gives ({@code v12}, {@code 5D}). The last
 * two are good only if no pinned jar has the word.
 */
final class WordCheck {
    /** Stands before the number of a name. */
    static final char MARK = 1;

    private static final String PACKAGE = OwnWords.PACKAGE + ".";
    private static final String KINDS = "cdgmfstqabulhkji";

    /** The kind of a mark whose number is the code of one sign, such as a comma. */
    private static final char SIGN_BY_CODE = 'h';

    private static final Pattern NUMBERED = Pattern.compile("[vmL][0-9]+|c[0-9]{1,6}|ci[0-9]+|[0-9]+[BCDFIJSZ]");

    /** How many different refused words are kept. */
    private static final int LIMIT = 10_000;

    private final Set<String> ofJars;
    private final Set<String> own;
    private final Map<String, Long> refused = new TreeMap<>();
    private final Map<String, Long> used = new TreeMap<>();
    private final StringBuilder unfinished = new StringBuilder();
    private boolean isMarked;
    private boolean isBehindPackage;
    private long words;

    WordCheck(final Set<String> ofJars, final Set<String> own) {
        this.ofJars = ofJars;
        this.own = own;
    }

    /** The refused words with their count. They may be names of the game: never for a log. */
    Map<String, Long> refused() {
        return this.refused;
    }

    /** The words of our own in the file with their count. */
    Map<String, Long> used() {
        return this.used;
    }

    long words() {
        return this.words;
    }

    void refuse(final String word) {
        if (this.refused.size() < LIMIT || this.refused.containsKey(word)) {
            this.refused.merge(word, 1L, Long::sum);
        }
    }

    /** Counts a word that was looked up elsewhere. */
    void count() {
        this.words++;
    }

    /** Whether a pinned file has the word. */
    boolean isOfJars(final String word) {
        return this.ofJars.contains(word);
    }

    /** Goes over the bytes of a text. */
    void read(final InputStream in) throws IOException {
        int known = 0; // how many signs of our package were read, which are not looked up yet
        for (int sign = in.read(); sign >= 0; sign = in.read()) {
            if (known > 0 && sign != PACKAGE.charAt(known)) {
                this.takePackageTo(known);
                known = 0;
            }
            if (known > 0 || (sign == PACKAGE.charAt(0) && this.unfinished.isEmpty() && !this.isMarked)) {
                known++;
            } else {
                this.take(sign);
            }
            if (known == PACKAGE.length()) {
                known = 0;
                this.words++;
                this.used.merge(OwnWords.PACKAGE, 1L, Long::sum);
                this.requireName();
                this.isBehindPackage = true;
            }
        }
        this.takePackageTo(known);
        this.end();
        this.requireName();
    }

    /** Takes the first signs of our package for what they are, as something else followed. */
    private void takePackageTo(final int count) {
        for (int i = 0; i < count; i++) {
            this.take(PACKAGE.charAt(i));
        }
    }

    private void take(final int sign) {
        if (JarWords.isPart(sign)) {
            this.unfinished.append((char) sign);
            return;
        }
        this.end();
        if (sign == MARK) {
            this.isMarked = true;
            this.isBehindPackage = false; // the mark is the name, and is looked at as every mark is
        }
        this.requireName();
        this.between(sign);
    }

    /** Refuses our package if what follows is no name. */
    private void requireName() {
        if (this.isBehindPackage) {
            this.isBehindPackage = false;
            this.refuse("(our package without a name behind it)");
        }
    }

    private void between(final int sign) {
        if (sign >= 127 || (sign < ' ' && sign != '\n' && sign != '\t' && sign != MARK)) {
            this.refuse("(a byte that is no plain sign)");
        } else if (sign == '"') {
            this.refuse("(a quote)");
        }
    }

    private void end() {
        if (this.isMarked || !this.unfinished.isEmpty()) {
            final String whole = this.unfinished.toString();
            if (!isNumber(whole)) {
                this.isBehindPackage = false;
            }
            this.look(this.isMarked ? this.behindMark(whole) : whole);
            this.unfinished.setLength(0);
            this.isMarked = false;
        }
    }

    /** What stands behind the number and the letter of its kind. */
    private String behindMark(final String word) {
        int at = 0;
        while (at < word.length() && word.charAt(at) <= '9') {
            at++;
        }
        if (at == 0 || at == word.length() || KINDS.indexOf(word.charAt(at)) < 0) {
            this.refuse("(a mark without a number)");
            return word;
        }
        if (word.charAt(at) == SIGN_BY_CODE && isLetterOrDigit(word.substring(0, at))) {
            this.refuse("(a letter or digit as the number of a sign)");
        }
        return word.substring(at + 1);
    }

    /** Whether a number is the code of a letter or a digit: a name could be spelled out with such marks. */
    private static boolean isLetterOrDigit(final String code) {
        final String digits = code.replaceFirst("^0+", "");
        return digits.length() < 4 && !digits.isEmpty() && JarWords.isPart(Integer.parseInt(digits));
    }

    private void look(final String word) {
        this.words++;
        if (isNumber(word)) {
            return;
        }
        final boolean isOwn = this.own.contains(word);
        if (this.ofJars.contains(word) || (!isOwn && !NUMBERED.matcher(word).matches())) {
            this.refuse(word);
        } else if (isOwn) {
            this.used.merge(word, 1L, Long::sum);
        }
    }

    private static boolean isNumber(final String word) {
        for (int i = 0; i < word.length(); i++) {
            if (word.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }
}
