package de.timscho.mccallgraphs.store;

import java.io.IOException;
import java.io.Serial;

/** A graph could not be had as it must be. The message says which one, and what to do where somebody can do something. */
public final class StoreException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    StoreException(final String message) {
        super(message);
    }

    StoreException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
