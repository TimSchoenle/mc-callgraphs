package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIOException;

import de.timscho.mccallgraphs.checks.XzProgram;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tukaani.xz.MemoryLimitException;

/** The program xz is the measure: what it reads, and what it refuses, has to be the same here. */
class UnpackerTest {
    private static final int SEED = 1;

    @TempDir
    private Path folder;

    private Path file;

    @BeforeEach
    void nameTheFile() {
        this.file = this.folder.resolve("one.txt.xz");
    }

    @Test
    void readsWhatTheProgramReads() throws IOException, InterruptedException {
        final byte[] noise = new byte[3 << 20];
        new Random(SEED).nextBytes(noise);
        final byte[] rows = "a row of a graph\t12\n".repeat(200_000).getBytes(StandardCharsets.US_ASCII);
        for (final byte[] content : List.of(new byte[0], new byte[] {7}, rows, noise)) {
            for (final String level : List.of("-1", Xz.FLOWS, Xz.STRONGEST)) {
                pack(this.file, level, content);
                assertThat(read(this.file)).isEqualTo(content).isEqualTo(readByProgram(this.file));
            }
        }
    }

    @Test
    void readsAFileOfSeveralParts() throws IOException, InterruptedException {
        pack(this.file, "-1", new byte[] {1, 2});
        Files.write(this.file, Files.readAllBytes(this.file), StandardOpenOption.APPEND);
        assertThat(read(this.file)).containsExactly(1, 2, 1, 2).isEqualTo(readByProgram(this.file));
    }

    @Test
    void refusesAFileCutAnywhere() throws IOException {
        pack(this.file, "-1", "some rows\n".repeat(50).getBytes(StandardCharsets.US_ASCII));
        final byte[] whole = Files.readAllBytes(this.file);
        for (int size = 0; size < whole.length; size++) {
            Files.write(this.file, Arrays.copyOf(whole, size));
            assertThatIOException().as("cut to " + size).isThrownBy(() -> read(this.file));
        }
    }

    @Test
    void refusesAFileWithAnyByteChanged() throws IOException {
        pack(this.file, "-1", "some rows\n".repeat(50).getBytes(StandardCharsets.US_ASCII));
        final byte[] whole = Files.readAllBytes(this.file);
        for (int at = 0; at < whole.length; at++) {
            final byte[] changed = whole.clone();
            changed[at] ^= 0x10;
            Files.write(this.file, changed);
            assertThatIOException().as("byte " + at).isThrownBy(() -> read(this.file));
        }
    }

    @Test
    void refusesAFileThatWantsMoreMemoryThanOursDo() throws IOException {
        pack(this.file, "--lzma2=preset=1,dict=65MiB", new byte[] {1});
        assertThatExceptionOfType(MemoryLimitException.class).isThrownBy(() -> read(this.file));
    }

    @Test
    void saysWhenAFileWasNotReadToItsEnd() throws IOException {
        pack(this.file, "-1", new byte[] {1, 2});
        final InputStream half = Unpacker.open(this.file);
        assertThat(half.read()).isEqualTo(1);
        assertThatIOException().isThrownBy(half::close).withMessageContaining("not read to its end");

        try (InputStream whole = Unpacker.open(this.file)) {
            assertThat(whole.readNBytes(2)).containsExactly(1, 2); // the end itself was not asked for
        }
    }

    /** Somebody who reads exactly the bytes there are gets no error from that; closing has to find the damage. */
    @Test
    void findsADamagedEndWhenItIsClosed() throws IOException {
        pack(this.file, "-1", new byte[] {1, 2});
        final byte[] whole = Files.readAllBytes(this.file);
        whole[whole.length - 1] ^= 1;
        Files.write(this.file, whole);
        final InputStream in = Unpacker.open(this.file);
        assertThat(in.readNBytes(2)).containsExactly(1, 2);
        assertThatIOException().isThrownBy(in::close);
    }

    static byte[] readByProgram(final Path file) throws IOException, InterruptedException {
        final Process xz = new ProcessBuilder(XzProgram.find().toString(), "--format=xz", "-dc")
                .redirectInput(file.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        final byte[] content = xz.getInputStream().readAllBytes();
        assertThat(xz.waitFor()).isZero();
        return content;
    }

    private static byte[] read(final Path file) throws IOException {
        try (InputStream in = Unpacker.open(file)) {
            return in.readAllBytes();
        }
    }

    private static void pack(final Path file, final String level, final byte[] content) throws IOException {
        try (OutputStream out = Xz.pack(file, level)) {
            out.write(content);
        }
    }
}
