package de.timscho.mccallgraphs.solve;

import java.time.ZoneId;

/** The time zone of every Java program of a run. The zone of the computer must not be able to change a result. */
public final class UtcZone {

    /** The argument that sets it when a virtual machine starts. */
    public static final String ARGUMENT = "-Duser.timezone=UTC";

    private static final ZoneId UTC = ZoneId.of("UTC");

    private UtcZone() {}

    /**
     * Whether this virtual machine runs in it.
     *
     * @return false if it was started without the argument on a computer with another zone
     */
    public static boolean isSet() {
        return ZoneId.systemDefault().equals(UTC);
    }
}
