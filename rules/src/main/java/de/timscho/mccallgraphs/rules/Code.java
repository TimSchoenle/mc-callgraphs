package de.timscho.mccallgraphs.rules;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** All stored method bodies, in the order of the files. They are held as their bytes and taken apart when asked for. */
final class Code {
    private final List<String> keys = new ArrayList<>();
    private final List<byte[]> texts = new ArrayList<>();
    private final Map<String, Integer> numbers = new HashMap<>();

    private Code() {}

    static Code read(final Path folder) throws IOException {
        final Code code = new Code();
        final List<Path> parts;
        try (Stream<Path> all = Files.list(folder)) {
            parts = all.filter(one -> String.valueOf(one.getFileName()).matches("code.*\\.txt\\.gz"))
                    .sorted()
                    .toList();
        }
        int last = 0;
        for (final Path part : parts) {
            last += code.part(part) ? 1 : 0;
        }
        if (last != 1) {
            throw new IOException("the parts of the code do not belong together: " + last + " of them are the last");
        }
        return code;
    }

    /** Reads a file; true if no part follows it. */
    private boolean part(final Path file) throws IOException {
        try (Rows rows = Rows.open(file)) {
            final ByteArrayOutputStream text = new ByteArrayOutputStream();
            final int before = this.keys.size();
            long statements = 0;
            while (rows.next()) {
                if (rows.data()[rows.from()] == 'M' && rows.data()[rows.from() + 1] == ' ') {
                    this.keep(text);
                    this.numbers.put(rows.row().split(" ", 3)[1], this.keys.size());
                    this.keys.add(rows.row().split(" ", 3)[1]);
                } else {
                    statements += rows.data()[rows.from()] == 'H' ? 0 : 1;
                    text.write('\n');
                }
                text.write(rows.data(), rows.from(), rows.to() - rows.from());
            }
            this.keep(text);
            final List<String> counted =
                    List.of(Integer.toString(this.keys.size() - before), Long.toString(statements));
            if (!rows.end().subList(2, rows.end().size() - 1).equals(counted)) {
                throw new IOException("a part of the code has other methods or statements than it says");
            }
            return rows.end().getLast().equals("last");
        }
    }

    private void keep(final ByteArrayOutputStream text) {
        if (text.size() > 0) {
            this.texts.add(text.toByteArray());
            text.reset();
        }
    }

    /** How many bodies there are. */
    int size() {
        return this.keys.size();
    }

    String key(final int number) {
        return this.keys.get(number);
    }

    Body body(final int number) {
        return Body.of(new String(this.texts.get(number), StandardCharsets.ISO_8859_1));
    }

    /** The body of a method, or null if none is stored. */
    @Nullable
    Body find(final String key) {
        final Integer number = this.numbers.get(key);
        return number == null ? null : this.body(number);
    }

    /** Whether the body has this text somewhere: a quick question before it is taken apart. */
    boolean has(final int number, final String text) {
        final byte[] all = this.texts.get(number);
        final byte[] wanted = text.getBytes(StandardCharsets.ISO_8859_1);
        for (int from = 0; from <= all.length - wanted.length; from++) {
            int same = 0;
            while (same < wanted.length && all[from + same] == wanted[same]) {
                same++;
            }
            if (same == wanted.length) {
                return true;
            }
        }
        return false;
    }
}
