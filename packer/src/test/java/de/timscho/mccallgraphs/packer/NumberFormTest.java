package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NumberFormTest {

    @ParameterizedTest
    @EnumSource(NumberForm.class)
    void readsBackWhatItWrote(final NumberForm form) throws IOException {
        final long[] numbers = {0, 1, 95, 96, 97, 127, 128, 9215, 9216, 1L << 31, 1L << 40};
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (final long number : numbers) {
            form.write(number, out);
        }
        final ByteArrayInputStream in = new ByteArrayInputStream(out.toByteArray());
        for (final long number : numbers) {
            assertThat(form.read(in)).isEqualTo(number);
        }
        assertThat(in.available()).isZero();
        assertThatExceptionOfType(EOFException.class).isThrownBy(() -> form.read(in));
    }

    @Test
    void writesNoNumberThatItWouldNotRead() throws IOException {
        final long end = Math.powExact(96L, 8);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        NumberForm.PUBLISHED.write(end - 1, out);
        assertThat(NumberForm.PUBLISHED.read(new ByteArrayInputStream(out.toByteArray())))
                .isEqualTo(end - 1);

        out.reset();
        for (final long number : new long[] {end, Long.MAX_VALUE, -1}) {
            assertThatExceptionOfType(IOException.class).isThrownBy(() -> NumberForm.PUBLISHED.write(number, out));
        }
        assertThat(out.size()).isZero();
    }

    @Test
    void publishesNoLetterNoDigitAndNoMark() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < 96 * 96 * 2; i++) {
            NumberForm.PUBLISHED.write(i, out);
        }
        for (final byte one : out.toByteArray()) {
            final char sign = (char) (one & 0xff);
            assertThat(sign == Mark.SIGN || (sign < 128 && Character.isLetterOrDigit(sign)))
                    .isFalse();
        }
    }

    @Test
    void refusesAByteThatIsNoPartOfANumber() {
        assertThatExceptionOfType(IOException.class)
                .isThrownBy(() -> NumberForm.PUBLISHED.read(new ByteArrayInputStream(new byte[] {'A'})));
    }
}
