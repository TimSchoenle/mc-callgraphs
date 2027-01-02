package de.timscho.mccallgraphs.solve;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;

/** Text rules shared by the files of format T and the key. */
final class CallGraphText {

    /** Orders strings by their UTF-8 bytes, unsigned: the order of every sorted file of format T. */
    static final Comparator<String> BYTE_ORDER = (left, right) ->
            Arrays.compareUnsigned(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));

    private CallGraphText() {}

    /**
     * Returns the lines as file text: each line followed by one LF.
     *
     * @param lines the lines, none containing a line break
     * @return the text
     * @throws IllegalArgumentException if a line contains a line break
     */
    static String lines(final Iterable<String> lines) {
        final StringBuilder text = new StringBuilder();
        for (final String line : lines) {
            if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("a line of the call graph contains a line break: " + line);
            }
            text.append(line).append('\n');
        }
        return text.toString();
    }

    /**
     * Returns the lowercase hexadecimal form of bytes.
     *
     * @param bytes the bytes
     * @return the hexadecimal text
     */
    static String hex(final byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
