package de.timscho.mccallgraphs.packer;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * The two ways a whole number is written in the binary files. A stored file has seven bits in each byte, the lowest
 * first. A published file must hold no letter and no digit by chance, as the leak check reads its bytes: so it counts
 * to the base of 96 with the 192 bytes that are no letter, no digit and not the sign of a {@link Mark}. The first 96 of
 * them end a number, the others say that it goes on.
 */
enum NumberForm {
    /** The form of a stored file. */
    STORED {
        @Override
        long read(final InputStream in) throws IOException {
            long value = 0;
            for (int shift = 0; shift < Long.SIZE; shift += 7) {
                final int one = next(in);
                value |= (one & 127L) << shift;
                if (one < 128) {
                    return value;
                }
            }
            throw new IOException("a number of too many bytes");
        }

        @Override
        void write(final long value, final OutputStream out) throws IOException {
            long left = value;
            while (left < 0 || left > 127) {
                out.write((int) ((left & 127) | 128));
                left >>>= 7;
            }
            out.write((int) left);
        }
    },
    /** The form of a published file. */
    PUBLISHED {
        @Override
        long read(final InputStream in) throws IOException {
            long value = 0;
            long unit = 1;
            for (int digit = Signs.DIGIT[next(in)]; digit >= 0; digit = Signs.DIGIT[next(in)]) {
                value += digit % Signs.BASE * unit;
                if (digit < Signs.BASE) {
                    return value;
                }
                unit *= Signs.BASE;
                if (unit == Signs.END) {
                    throw new IOException("a number of too many bytes");
                }
            }
            throw new IOException("a byte that is no part of a number");
        }

        @Override
        void write(final long value, final OutputStream out) throws IOException {
            if (value < 0 || value >= Signs.END) {
                throw new IOException("a number below zero or of too many bytes");
            }
            long left = value;
            while (left >= Signs.BASE) {
                out.write(Signs.SIGN[Signs.BASE + (int) (left % Signs.BASE)]);
                left /= Signs.BASE;
            }
            out.write(Signs.SIGN[(int) left]);
        }
    };

    abstract long read(InputStream in) throws IOException;

    abstract void write(long value, OutputStream out) throws IOException;

    private static int next(final InputStream in) throws IOException {
        final int one = in.read();
        if (one < 0) {
            throw new EOFException("a file that ends inside a number");
        }
        return one;
    }

    /** The byte of each digit, and the digit of each byte or -1. */
    private static final class Signs {
        private static final int BASE = 96;
        /** The first number that is not written: it would need nine digits, more than any file of a graph has. */
        private static final long END = (long) BASE * BASE * BASE * BASE * BASE * BASE * BASE * BASE;

        private static final int[] SIGN = new int[2 * BASE];
        private static final int[] DIGIT = new int[256];

        static {
            int count = 0;
            for (int i = 0; i < DIGIT.length; i++) {
                final boolean isLetter = (i >= 'A' && i <= 'Z') || (i >= 'a' && i <= 'z');
                if (i == Mark.SIGN || isLetter || (i >= '0' && i <= '9') || count == SIGN.length) {
                    DIGIT[i] = -1;
                } else {
                    DIGIT[i] = count;
                    SIGN[count] = i;
                    count++;
                }
            }
        }
    }
}
