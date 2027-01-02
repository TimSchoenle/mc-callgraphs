package de.timscho.mccallgraphs.rules;

/** A rule met something it does not understand, so it marks nothing. */
final class StandsDownException extends Exception {
    private static final long serialVersionUID = 1L;

    StandsDownException(final String reason) {
        super(reason);
    }

    String reason() {
        return String.valueOf(this.getMessage());
    }
}
