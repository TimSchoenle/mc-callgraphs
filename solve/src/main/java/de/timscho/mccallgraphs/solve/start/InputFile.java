package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Checksum;
import de.timscho.mccallgraphs.fetch.WantedFile;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * A file the analysis reads, as {@code inputs.tsv} of the version names it.
 *
 * @param role what it is for
 * @param name its name: of a library the coordinate, of a file of the runtime the path in the runtime's folder
 * @param wanted where it is and how it is checked
 */
record InputFile(Role role, String name, WantedFile wanted) {

    /** The number of columns of its row. */
    static final int COLUMNS = 6;

    /** What a file is for. */
    enum Role {
        CLIENT,
        SERVER,
        LIBRARY,
        RUNTIME,
        /** The version file that names the other files. */
        VERSION;

        /** The word for this role in the table. */
        String word() {
            return this.name().toLowerCase(Locale.ROOT);
        }
    }

    /** Whether a run of this side reads the file. */
    boolean isFor(final Side side) {
        return switch (this.role) {
            case LIBRARY -> side == Side.CLIENT;
            case SERVER -> side == Side.SERVER;
            case CLIENT, RUNTIME, VERSION -> true;
        };
    }

    /** The file name at the end of the address. */
    String file() {
        final String path = this.wanted.address().getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static InputFile of(final List<String> row) throws RefusedException {
        try {
            final Role role = role(row.get(0));
            return new InputFile(
                    role,
                    row.get(1),
                    new WantedFile(
                            URI.create(row.get(2)),
                            Long.parseLong(row.get(3)),
                            List.of(Checksum.sha1(row.get(4)), Checksum.sha256(row.get(5)))));
        } catch (final IllegalArgumentException e) {
            throw new RefusedException(
                    Fault.Kind.TABLE, "inputs.tsv: " + e.getMessage() + " in " + String.join(" ", row));
        }
    }

    private static Role role(final String word) {
        for (final Role role : Role.values()) {
            if (role.word().equals(word)) {
                return role;
            }
        }
        throw new IllegalArgumentException("unknown role " + word);
    }
}
