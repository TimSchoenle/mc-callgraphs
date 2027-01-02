package de.timscho.mccallgraphs.fetch;

import java.io.IOException;
import java.io.Serial;

/** A file could not be had as it must be. The message names the file and its address. */
public final class FetchException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    FetchException(final String message) {
        super(message);
    }

    FetchException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
