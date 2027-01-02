package de.timscho.mccallgraphs.solve;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * The binary layout of the solved-fact export ({@link SolvedExport}, read by {@link SolvedGraphFile}): one file per
 * family in one directory, each starting with the line {@code PXSOLVED <file> <format>}, then unsigned LEB128 varints
 * (little-endian groups of seven bits) and length-prefixed UTF-8 texts. Every id is dense from 0; a reference that may
 * be absent is written as the id plus one, 0 standing for none.
 */
final class SolvedFormat {

    /** The export format: a change of any family's layout raises it, and a reader refuses any other. */
    static final int FORMAT = 4;

    /** The first word of every family file. */
    static final String MAGIC = "PXSOLVED";

    /** The suffix of the export directory beside the version's call graph directory. */
    static final String DIRECTORY_SUFFIX = "-solved";

    private static final int GROUP_BITS = 7;
    private static final int GROUP_MASK = 0x7F;
    private static final int CONTINUATION = 0x80;
    private static final int LONG_BITS = 64;

    /** The families of the export, each in its own file. */
    enum Family {
        /** The export format, the solve key, the context mode, the counts and the digests of the other families. */
        HEADER("header.bin"),
        /** The texts the other families refer to by id. */
        STRINGS("strings.bin"),
        /** The methods: reached ones and every method another family names. */
        METHODS("methods.bin"),
        /** The contexts' texts, id 0 the empty context. */
        CONTEXTS("contexts.bin"),
        /** The context methods: method and context. */
        NODES("nodes.bin"),
        /** Per context method its call sites with edges and their callees. */
        EDGES("edges.bin"),
        /** The distinct receiver object sets and the lambda results that hold an object. */
        PTS("pts.bin"),
        /** The objects the receiver sets name. */
        OBJECTS("objects.bin"),
        /** The calls the analysis reported unresolved in client methods. */
        UNRESOLVED("unresolved-calls.bin"),
        /** The calls in no method's IR. */
        SYNTHETIC("synthetic.bin"),
        /** The plugins' results. */
        PLUGINS("plugins.bin"),
        /** The classes the analysis could not find. */
        PHANTOMS("phantoms.bin");

        private final String file;

        Family(final String file) {
            this.file = file;
        }

        /** The family's file name. */
        String file() {
            return this.file;
        }
    }

    private SolvedFormat() {}

    /** The first line of a family's file. */
    static byte[] headerLine(final Family family) {
        return (MAGIC + " " + family.file() + " " + FORMAT + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** The bytes of one family being written. */
    static final class Out {

        /** The bytes a writer gathers before it hands them to its sink. */
        static final int BUFFER_BYTES = 1 << 16;

        /** The buffer of a writer kept in memory, whose own byte stream already grows as needed. */
        private static final int MEMORY_BUFFER_BYTES = 1 << 8;

        private final OutputStream sink;
        private final @Nullable ByteArrayOutputStream memory;
        private final byte[] buffer;
        private int used;

        /**
         * Starts a family's file with its first line, kept in memory for {@link #toByteArray}.
         *
         * @param family the family
         */
        Out(final Family family) {
            this(family, new ByteArrayOutputStream(), MEMORY_BUFFER_BYTES);
        }

        /**
         * Starts a family's file with its first line, written to a sink in pieces of the buffer's size; {@link #flush}
         * hands over the rest. A failed write of the sink surfaces as an {@link UncheckedIOException}.
         *
         * @param family the family
         * @param sink where the bytes go
         * @param bufferBytes the buffer's size, at least 1
         * @throws IllegalArgumentException if the buffer size is below 1
         */
        Out(final Family family, final OutputStream sink, final int bufferBytes) {
            if (bufferBytes < 1) {
                throw new IllegalArgumentException("a buffer of " + bufferBytes + " bytes");
            }
            this.sink = sink;
            this.memory = sink instanceof ByteArrayOutputStream bytes ? bytes : null;
            this.buffer = new byte[bufferBytes];
            this.bytes(headerLine(family));
        }

        /**
         * Writes an unsigned varint.
         *
         * @param value the value, never negative
         * @return this
         * @throws IllegalArgumentException if the value is negative
         */
        Out varint(final long value) {
            if (value < 0) {
                throw new IllegalArgumentException("a varint is unsigned: " + value);
            }
            long rest = value;
            while ((rest & ~GROUP_MASK) != 0) {
                this.write((int) ((rest & GROUP_MASK) | CONTINUATION));
                rest >>>= GROUP_BITS;
            }
            this.write((int) rest);
            return this;
        }

        /**
         * Writes a length-prefixed UTF-8 text.
         *
         * @param value the text
         * @return this
         */
        Out text(final String value) {
            final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
            this.varint(utf8.length);
            this.bytes(utf8);
            return this;
        }

        /**
         * Hands the buffered bytes to the sink.
         *
         * @throws UncheckedIOException if the sink refuses them
         */
        void flush() {
            try {
                this.sink.write(this.buffer, 0, this.used);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            this.used = 0;
        }

        /**
         * The bytes written, for a writer kept in memory.
         *
         * @throws IllegalStateException if the writer writes to another sink
         */
        byte[] toByteArray() {
            if (this.memory == null) {
                throw new IllegalStateException("the family is written to a sink, not kept in memory");
            }
            this.flush();
            return this.memory.toByteArray();
        }

        private void write(final int value) {
            if (this.used == this.buffer.length) {
                this.flush();
            }
            this.buffer[this.used++] = (byte) value;
        }

        private void bytes(final byte[] values) {
            int offset = 0;
            while (offset < values.length) {
                if (this.used == this.buffer.length) {
                    this.flush();
                }
                final int length = Math.min(values.length - offset, this.buffer.length - this.used);
                System.arraycopy(values, offset, this.buffer, this.used, length);
                this.used += length;
                offset += length;
            }
        }
    }

    /**
     * The bytes of one family being read, streamed from its source through a buffer of a fixed size, so a family of
     * any length is read without holding it whole; every read past the end refuses the family as truncated.
     */
    static final class In {

        /** The bytes a reader gathers from its source per read: the most of a family it holds at once. */
        static final int BUFFER_BYTES = 1 << 16;

        private final Family family;
        private final InputStream source;
        private final byte[] buffer;
        private int position;
        private int limit;

        /** The family's bytes not yet read from the source. */
        private long unread;

        /**
         * Starts reading a family's file held in memory after its first line.
         *
         * @param family the family
         * @param bytes the file's bytes
         * @throws IllegalStateException if the file does not start with the family's line of this format
         */
        In(final Family family, final byte[] bytes) {
            this(
                    family,
                    new ByteArrayInputStream(bytes),
                    bytes.length,
                    Math.max(1, Math.min(bytes.length, BUFFER_BYTES)));
        }

        /**
         * Starts reading a family's file from a source after its first line.
         *
         * @param family the family
         * @param source the file's bytes, of which this reads at most {@code size} and then checks the end
         * @param size the file's length in bytes
         * @param bufferBytes the most bytes read from the source at once, at least 1
         * @throws IllegalStateException if the file does not start with the family's line of this format
         * @throws UncheckedIOException if the source cannot be read
         */
        In(final Family family, final InputStream source, final long size, final int bufferBytes) {
            if (bufferBytes < 1) {
                throw new IllegalArgumentException("a read buffer of " + bufferBytes + " bytes");
            }
            this.family = family;
            this.source = source;
            this.buffer = new byte[bufferBytes];
            this.unread = size;
            final byte[] header = headerLine(family);
            if (size < header.length || !Arrays.equals(this.bytes(header.length), header)) {
                throw new IllegalStateException(
                        "not the solved export family " + family.file() + " of format " + FORMAT);
            }
        }

        /**
         * Reads an unsigned varint.
         *
         * @return the value
         * @throws IllegalStateException if the family ends inside it or it is longer than 64 bits
         */
        long varint() {
            long value = 0;
            int shift = 0;
            while (true) {
                if (this.position == this.limit) {
                    this.fill();
                }
                final int next = this.buffer[this.position++] & 0xFF;
                value |= (long) (next & GROUP_MASK) << shift;
                if ((next & CONTINUATION) == 0) {
                    if (value < 0) {
                        throw new IllegalStateException("a varint above the signed range in " + this.family.file());
                    }
                    return value;
                }
                shift += GROUP_BITS;
                if (shift >= LONG_BITS) {
                    throw new IllegalStateException("a varint longer than 64 bits in " + this.family.file());
                }
            }
        }

        /**
         * Reads a varint that is a count, an id or an index.
         *
         * @return the value
         * @throws IllegalStateException if it does not fit an int
         */
        int index() {
            final long value = this.varint();
            if (value > Integer.MAX_VALUE) {
                throw new IllegalStateException("an index above the int range in " + this.family.file());
            }
            return (int) value;
        }

        /**
         * Reads a count of entries that each take at least one byte, so a corrupt count never allocates past the file.
         *
         * @return the count
         * @throws IllegalStateException if fewer bytes are left than the count
         */
        int count() {
            final int count = this.index();
            if (count > this.remaining()) {
                throw this.truncated();
            }
            return count;
        }

        /**
         * Reads a length-prefixed UTF-8 text.
         *
         * @return the text
         */
        String text() {
            return new String(this.bytes(this.count()), StandardCharsets.UTF_8);
        }

        /**
         * Checks that the family holds nothing more, neither within its length nor in its source.
         *
         * @throws IllegalStateException if bytes are left
         * @throws UncheckedIOException if the source cannot be read
         */
        void end() {
            final boolean more;
            try {
                more = this.remaining() != 0 || this.source.read() != -1;
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            if (more) {
                throw new IllegalStateException("bytes after the last record of " + this.family.file());
            }
        }

        /** The family's bytes not yet read, buffered or not. */
        private long remaining() {
            return this.unread + (this.limit - this.position);
        }

        /** The next bytes of the family, across as many reads from the source as they need. */
        private byte[] bytes(final int length) {
            final byte[] value = new byte[length];
            int copied = 0;
            while (copied < length) {
                if (this.position == this.limit) {
                    this.fill();
                }
                final int chunk = Math.min(length - copied, this.limit - this.position);
                System.arraycopy(this.buffer, this.position, value, copied, chunk);
                this.position += chunk;
                copied += chunk;
            }
            return value;
        }

        /** Reads the next bytes of the family from the source into the empty buffer. */
        private void fill() {
            if (this.unread == 0) {
                throw this.truncated();
            }
            final int read;
            try {
                read = this.source.read(this.buffer, 0, (int) Math.min(this.buffer.length, this.unread));
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            if (read <= 0) {
                throw this.truncated();
            }
            this.position = 0;
            this.limit = read;
            this.unread -= read;
        }

        private IllegalStateException truncated() {
            return new IllegalStateException("the solved export family " + this.family.file() + " is truncated");
        }
    }
}
