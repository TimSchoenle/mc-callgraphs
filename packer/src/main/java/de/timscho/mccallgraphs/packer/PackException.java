package de.timscho.mccallgraphs.packer;

import java.io.Serial;

/**
 * A step that did not end well. The message may be printed in a public log: it holds the code, the step and counts, and
 * never a name or a text of the game.
 */
public final class PackException extends Exception {
    @Serial
    private static final long serialVersionUID = 1L;

    private final Code code;

    /** What went wrong. */
    public enum Code {
        /** A file the step needs is not there. */
        MISSING_FILE,
        /** A program the step needs, such as xz, is not on this machine. */
        MISSING_PROGRAM,
        /** The folder to write to exists already. */
        TARGET_EXISTS,
        /** An input is not the file the graph was made from. */
        WRONG_PIN,
        /** The files have a form this version does not know. */
        UNKNOWN_FORM,
        /** A name or text has no number, so nothing may be published. */
        TEXT_LEFT_OVER,
        /** The rest holds the body of a method that stands in a pinned file, so nothing may be published. */
        PINNED_BODY,
        /** A number points to nothing. */
        BAD_NUMBER,
        /** A rebuilt file is not the one that was published. */
        CONTENT_DIFFERS,
        /** The process that makes the method bodies failed. */
        FRONT_END_FAILED,
        /** Reading or writing failed. */
        IO
    }

    /**
     * Makes the exception.
     *
     * @param code what went wrong
     * @param detail the step and counts, nothing of the game
     */
    public PackException(final Code code, final String detail) {
        super(code + ": " + detail);
        this.code = code;
    }

    /**
     * Makes the exception for another one, whose message is not repeated, as it may name a file.
     *
     * @param code what went wrong
     * @param detail the step and counts, nothing of the game
     * @param cause the other exception
     */
    public PackException(final Code code, final String detail, final Throwable cause) {
        super(code + ": " + detail, cause);
        this.code = code;
    }

    /**
     * What went wrong.
     *
     * @return the code
     */
    public Code code() {
        return this.code;
    }
}
