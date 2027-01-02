package de.timscho.mccallgraphs.packer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Goes through a text file of a graph once, row by row. Only a line feed ends a row; its bytes are kept as they are. */
final class TextFile {
    private static final int BUFFER = 1 << 16;

    private TextFile() {}

    static void copy(final InputStream in, final OutputStream out, final RowChange change)
            throws IOException, PackException {
        // a file without a line feed would be collected whole, so no row grows further than one part beyond the limit
        final ByteArrayOutputStream row = new ByteArrayOutputStream();
        final byte[] part = new byte[BUFFER];
        int count = in.read(part);
        while (count >= 0) {
            int from = 0;
            for (int i = 0; i < count; i++) {
                if (part[i] == '\n') {
                    row.write(part, from, i - from);
                    write(row, out, change);
                    out.write('\n');
                    from = i + 1;
                }
            }
            row.write(part, from, count - from);
            if (row.size() > Limit.ROW) {
                throw new Limit.PassedException();
            }
            count = in.read(part);
        }
        write(row, out, change);
    }

    private static void write(final ByteArrayOutputStream row, final OutputStream out, final RowChange change)
            throws IOException, PackException {
        out.write(change.of(row.toString(StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1));
        row.reset();
    }
}
