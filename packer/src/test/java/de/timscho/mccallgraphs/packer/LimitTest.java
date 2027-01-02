package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class LimitTest {

    /** These rows never end, so without the limit each of them would fill the memory. */
    @Test
    void endsARowThatNeverEnds() {
        for (final String name : new String[] {"classes.txt", "sets.bin", "calls.bin"}) {
            final Endless in = new Endless();
            assertThatExceptionOfType(Limit.PassedException.class)
                    .isThrownBy(() -> NumbersForm.copy(
                            name,
                            in,
                            OutputStream.nullOutputStream(),
                            NumberForm.PUBLISHED,
                            NumberForm.STORED,
                            row -> row));
            assertThat(in.count).as(name).isLessThan(2L * Limit.ROW);
        }
    }

    @Test
    void handsOnAsManyBytesAsMayCome() throws IOException {
        final byte[] data = {1, 2, 3};
        assertThat(Limit.of(new ByteArrayInputStream(data), 3).readAllBytes()).isEqualTo(data);
        final InputStream shorter = Limit.of(new ByteArrayInputStream(data), 2);
        assertThatExceptionOfType(Limit.PassedException.class).isThrownBy(shorter::readAllBytes);
        final InputStream single = Limit.of(new ByteArrayInputStream(data), 1);
        assertThat(single.read()).isEqualTo(1);
        assertThatExceptionOfType(Limit.PassedException.class).isThrownBy(single::read);
    }

    @Test
    void takesAsManyBytesAsMayCome() throws IOException {
        final ByteArrayOutputStream made = new ByteArrayOutputStream();
        final OutputStream out = Limit.of(made, 3);
        out.write(new byte[] {1, 2});
        out.write(3);
        assertThatExceptionOfType(Limit.PassedException.class).isThrownBy(() -> out.write(4));
        assertThatExceptionOfType(Limit.PassedException.class).isThrownBy(() -> out.write(new byte[] {4}));
        assertThat(made.toByteArray()).containsExactly(1, 2, 3);
    }

    @Test
    void aSizeThatIsTooLargeToMultiplyStaysALimit() {
        assertThat(Limit.published(0)).isPositive();
        assertThat(Limit.published(Long.MAX_VALUE - 1)).isEqualTo(Long.MAX_VALUE);
    }

    private static final class Endless extends InputStream {
        private long count;

        @Override
        public int read() {
            this.count++;
            return '-';
        }

        @Override
        public int read(final byte[] data, final int from, final int size) {
            Arrays.fill(data, from, from + size, (byte) '-');
            this.count += size;
            return size;
        }
    }
}
