package de.timscho.mccallgraphs.solve.digest;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The first 128 bits of a SHA-256.
 *
 * @param high the first 64 of them
 * @param low the other 64
 */
record Mark(long high, long low) {

    /** Each character of the text is one byte of the file it was read from. */
    static Mark of(final String text) {
        return of(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    static Mark of(final byte[] bytes) {
        final ByteBuffer whole = ByteBuffer.wrap(sha256().digest(bytes));
        return new Mark(whole.getLong(), whole.getLong());
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }

    /** 32 hexadecimal digits. */
    String text() {
        return HexFormat.of().toHexDigits(this.high) + HexFormat.of().toHexDigits(this.low);
    }
}
