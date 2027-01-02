package de.timscho.mccallgraphs.checks;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Looks through a published file of numbers. A name could hide in it in two ways: as letters, or letter by letter as
 * numbers, whose bytes are no letters. So the file is read by the shape its kind has, to its last byte: every text in
 * it goes through the {@link WordCheck}, every other byte must be part of a number, and numbers in a row that spell a
 * name of the pinned files are refused as well. It reads the form by itself and shares no code with the writer.
 */
final class NumbersCheck {
    private static final int BASE = 96;
    private static final int LONGEST_TEXT = 1 << 24;
    private static final int LONGEST_NUMBER = 10;

    /** Shorter names, and those of fewer different letters, can come about by chance from numbers in a row. */
    private static final int SHORTEST_NAME = 8;

    private static final int FEWEST_LETTERS = 4;

    /** Inside a longer run of letters, names up to this length are looked for; the run as a whole always is. */
    private static final int LONGEST_NAME = 100;

    /** The digit each byte stands for; from {@link #BASE} on the number goes on. No letter, digit or mark has one. */
    private static final int[] DIGIT = digits();

    private final InputStream in;
    private final WordCheck check;

    /** The letters that the last numbers in a row would be. */
    private final StringBuilder spelled = new StringBuilder();

    private long sets;

    NumbersCheck(final InputStream in, final WordCheck check) {
        this.in = in;
        this.check = check;
    }

    /** Reads the file of this kind to its end, and refuses it if it has another shape. */
    void read(final String kind) throws IOException {
        try {
            this.row();
            switch (kind) {
                case "calls" -> {
                    this.calls();
                    this.row();
                    this.requireEnd();
                }
                case "variables" -> {
                    this.variables();
                    this.row();
                    this.requireEnd();
                }
                case "heap", "sets" -> this.numbersToTheEnd();
                default -> throw new ShapeException();
            }
            this.endOfSpelled();
        } catch (ShapeException | EOFException _) {
            this.check.refuse("(a file of numbers with another shape)");
        }
    }

    private void row() throws IOException {
        final StringBuilder row = new StringBuilder();
        for (int one = this.next(); one != '\n'; one = this.next()) {
            if (row.length() == LONGEST_TEXT) {
                throw new ShapeException();
            }
            row.append((char) one);
        }
        this.look(row.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    private void calls() throws IOException {
        this.number();
        this.texts();
        this.texts();
        for (long methods = this.number(); methods > 0; methods--) {
            this.number();
            for (long places = this.number(); places > 0; places--) {
                this.number();
                this.targets();
            }
        }
    }

    private void targets() throws IOException {
        for (long targets = this.number(); targets > 0; targets--) {
            if (this.number() == 0) {
                this.text();
            }
            if (this.number() == this.sets) {
                this.sets++;
                this.numbers(this.number() * 3);
            }
        }
    }

    private void variables() throws IOException {
        for (long methods = this.number(); methods > 0; methods--) {
            this.text();
            for (long variables = this.number(); variables > 0; variables--) {
                this.number();
                this.numbers(this.number() * 2);
            }
        }
    }

    private void numbers(final long count) throws IOException {
        for (long i = 0; i < count; i++) {
            this.number();
        }
    }

    private void numbersToTheEnd() throws IOException {
        for (int one = this.in.read(); one >= 0; one = this.in.read()) {
            this.number(one);
        }
    }

    private void requireEnd() throws IOException {
        if (this.in.read() >= 0) {
            throw new ShapeException();
        }
    }

    private void texts() throws IOException {
        for (long texts = this.number(); texts > 0; texts--) {
            this.text();
        }
    }

    private void text() throws IOException {
        final long size = this.number();
        if (size > LONGEST_TEXT) {
            throw new ShapeException();
        }
        final byte[] text = this.in.readNBytes((int) size);
        if (text.length < size) {
            throw new EOFException();
        }
        this.endOfSpelled();
        this.look(text);
    }

    private void look(final byte[] text) throws IOException {
        this.check.read(new ByteArrayInputStream(text));
    }

    private long number() throws IOException {
        return this.number(this.next());
    }

    private long number(final int first) throws IOException {
        long value = 0;
        long unit = 1;
        int digit = DIGIT[first];
        for (int i = 1; digit >= BASE; i++) {
            if (i == LONGEST_NUMBER) {
                throw new ShapeException();
            }
            value += (digit - BASE) * unit;
            unit *= BASE;
            digit = DIGIT[this.next()];
        }
        if (digit < 0) {
            throw new ShapeException();
        }
        value += digit * unit;
        this.spell(value);
        return value;
    }

    private int next() throws IOException {
        final int one = this.in.read();
        if (one < 0) {
            throw new EOFException();
        }
        return one;
    }

    private void spell(final long value) {
        if (value > 'z' || !JarWords.isPart((int) value)) {
            this.endOfSpelled();
            return;
        }
        this.spelled.append((char) value);
    }

    private void endOfSpelled() {
        if (this.spelled.length() >= SHORTEST_NAME) {
            this.lookIn(this.spelled.toString());
        }
        this.spelled.setLength(0);
    }

    /** A name can stand between other numbers that are codes of letters too. */
    private void lookIn(final String run) {
        if (run.length() > LONGEST_NAME) {
            this.lookSpelled(run);
        }
        for (int from = 0; from + SHORTEST_NAME <= run.length(); from++) {
            final int last = Math.min(run.length(), from + LONGEST_NAME);
            for (int to = from + SHORTEST_NAME; to <= last; to++) {
                this.lookSpelled(run.substring(from, to));
            }
        }
    }

    private void lookSpelled(final String name) {
        if (this.check.isOfJars(name)
                && !isAscending(name)
                && name.chars().distinct().count() >= FEWEST_LETTERS) {
            this.check.refuse(name);
        }
    }

    /** Whether each letter is larger than the one before, as in a list of places. */
    private static boolean isAscending(final String name) {
        for (int i = 1; i < name.length(); i++) {
            if (name.charAt(i) <= name.charAt(i - 1)) {
                return false;
            }
        }
        return true;
    }

    private static int[] digits() {
        final int[] digits = new int[256];
        int count = 0;
        for (int i = 0; i < digits.length; i++) {
            digits[i] = i == WordCheck.MARK || JarWords.isPart(i) || count == 2 * BASE ? -1 : count++;
        }
        return digits;
    }

    /** The file is none of its kind. */
    private static final class ShapeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
