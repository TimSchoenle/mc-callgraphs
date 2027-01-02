package de.timscho.mccallgraphs.fetch;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * The checksum a file must have.
 *
 * @param algorithm how it is made
 * @param value its value, in lower case hexadecimal digits
 */
public record Checksum(Algorithm algorithm, String value) {

    private static final Pattern HEX = Pattern.compile("[0-9a-f]+");

    /** The checksums that lists of files give. */
    public enum Algorithm {
        /** What the version files of the game give. It shows damage, but is no proof against a file made to deceive. */
        SHA_1("SHA-1", 40),
        /** What the keys of the graphs give. */
        SHA_256("SHA-256", 64);

        private final String javaName;
        private final int digits;

        Algorithm(final String javaName, final int digits) {
            this.javaName = javaName;
            this.digits = digits;
        }

        MessageDigest digest() {
            try {
                return MessageDigest.getInstance(this.javaName);
            } catch (final NoSuchAlgorithmException e) {
                throw new IllegalStateException("every Java has " + this.javaName, e);
            }
        }
    }

    /** Refuses a value that is no checksum of the algorithm. */
    public Checksum {
        if (value.length() != algorithm.digits || !HEX.matcher(value).matches()) {
            throw new IllegalArgumentException("no " + algorithm.javaName + " checksum: " + value);
        }
    }

    /**
     * A SHA-1 checksum.
     *
     * @param value its 40 digits
     */
    public static Checksum sha1(final String value) {
        return new Checksum(Algorithm.SHA_1, value);
    }

    /**
     * A SHA-256 checksum.
     *
     * @param value its 64 digits
     */
    public static Checksum sha256(final String value) {
        return new Checksum(Algorithm.SHA_256, value);
    }

    @Override
    public String toString() {
        return this.algorithm.javaName + " " + this.value;
    }
}
