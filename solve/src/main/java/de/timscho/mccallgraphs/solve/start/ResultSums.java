package de.timscho.mccallgraphs.solve.start;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * A checksum for each file of a result, to compare it with a result on another machine.
 *
 * <p>It is over the unpacked content, as two systems may pack the same content differently. The first line of a file with
 * raw facts names the run; that name is left out, as it is another one in every place.
 */
final class ResultSums {

    private static final Pattern RUN = Pattern.compile("(# raw \\d+ [\\w-]+) [0-9a-f]{64}");

    /** A longer first line names no run. */
    private static final int HEAD = 200;

    /** What a file of a result can be called. Everybody can read the lines, so no other name may come into them. */
    private static final Pattern PLAIN = Pattern.compile("(graph|merged|raw2)/[a-z0-9-]+(\\.[a-z0-9]+){1,2}");

    private ResultSums() {}

    /**
     * The lines: file, bytes, SHA-256.
     *
     * @throws RefusedException if a folder of the result is empty or a file has a name no run gives
     */
    static List<String> of(final RunFolder folder) throws IOException, RefusedException {
        final List<String> lines = new ArrayList<>();
        for (final Path file : ResultFiles.all(folder)) {
            final String name = ResultFiles.name(folder, file);
            if (!PLAIN.matcher(name).matches()) {
                throw new RefusedException(Fault.Kind.RESULT, "no file of a result: " + name);
            }
            lines.add(name + "\t" + sum(file));
        }
        return List.copyOf(lines);
    }

    private static String sum(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file);
                InputStream content = file.toString().endsWith(".gz") ? new GZIPInputStream(in, 1 << 16) : in;
                Counted counted = new Counted(withoutRun(content))) {
            final String sum = Digests.of(counted);
            return counted.bytes + "\t" + sum;
        }
    }

    private static InputStream withoutRun(final InputStream content) throws IOException {
        final PushbackInputStream in = new PushbackInputStream(content, HEAD);
        final byte[] head = in.readNBytes(HEAD);
        int end = 0;
        while (end < head.length && head[end] != '\n') {
            end++;
        }
        final Matcher matcher = RUN.matcher(new String(head, 0, end, StandardCharsets.ISO_8859_1));
        if (!matcher.matches()) {
            in.unread(head);
            return in;
        }
        in.unread(head, end, head.length - end);
        return new SequenceInputStream(
                new ByteArrayInputStream(matcher.group(1).getBytes(StandardCharsets.ISO_8859_1)), in);
    }

    /** Counts what is read. */
    private static final class Counted extends InputStream {

        private final InputStream in;
        private long bytes;

        private Counted(final InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            final int one = this.in.read();
            this.bytes += one < 0 ? 0 : 1;
            return one;
        }

        @Override
        public int read(final byte[] target, final int from, final int most) throws IOException {
            final int read = this.in.read(target, from, most);
            this.bytes += Math.max(read, 0);
            return read;
        }

        @Override
        public void close() throws IOException {
            this.in.close();
        }
    }
}
