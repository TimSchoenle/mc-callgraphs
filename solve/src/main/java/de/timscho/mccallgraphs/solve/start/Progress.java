package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Follows the output of a running analysis; each call reads only what is new. */
final class Progress {

    private static final Pattern WORLD = Pattern.compile("(?m)^\\d+ classes with \\d+ methods in the world");
    private static final Pattern STATE =
            Pattern.compile("PTA progress: elapsed_s=(\\d+).*? methods=(\\d+) cs_call_edges=(\\d+)");
    private static final int PART = 1 << 24;

    private final Path log;
    private long read;
    private Optional<String> world = Optional.empty();
    private String state = "not started";
    private boolean begun;

    Progress(final Path log) {
        this.log = log;
    }

    /** Reads the whole lines that are new. */
    void update() throws IOException {
        if (!Files.exists(this.log)) {
            return;
        }
        try (RandomAccessFile file = new RandomAccessFile(this.log.toFile(), "r")) {
            while (this.read < file.length()) {
                file.seek(this.read);
                final byte[] part = new byte[(int) Math.min(PART, file.length() - this.read)];
                file.readFully(part);
                int end = part.length;
                while (end > 0 && part[end - 1] != '\n') {
                    end--;
                }
                if (end == 0) {
                    return;
                }
                this.read += end;
                this.take(new String(part, 0, end, StandardCharsets.UTF_8));
            }
        }
    }

    private void take(final String text) {
        final Matcher said = WORLD.matcher(text);
        if (this.world.isEmpty() && said.find()) {
            this.world = Optional.of(said.group());
        }
        final Matcher matcher = STATE.matcher(text);
        while (matcher.find()) {
            this.begun = true;
            this.state = matcher.group(1) + " s in the analysis, " + matcher.group(2) + " methods, " + matcher.group(3)
                    + " calls";
        }
    }

    /** What the analysis said about the classes it reads. */
    Optional<String> world() {
        return this.world;
    }

    /** Whether the analysis works on the calls. Before that it has read all settings, lists and notes. */
    boolean hasBegun() {
        return this.begun;
    }

    /** The newest counts, without any name. */
    String state() {
        return this.state;
    }
}
