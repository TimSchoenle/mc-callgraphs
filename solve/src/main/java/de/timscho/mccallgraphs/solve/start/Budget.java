package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;

/** What a step takes of the machine: memory of a process and room on the disk, in megabytes. */
final class Budget {

    /** The room a run of a client took was 2,200 MB; the rest is for what the later steps write. */
    static final long DISK = 5_000;

    private static final long MEGABYTE = 1 << 20;
    private static final long KILOBYTES = 1 << 10;
    private static final Path SYSTEM = Path.of("/proc");

    private final Path folder;
    private final long freeAtStart;
    private long memory;
    private long leastFree;

    Budget(final Path folder) throws IOException {
        this.folder = folder;
        this.freeAtStart = this.freeDisk();
        this.leastFree = this.freeAtStart;
    }

    /** Takes one more look at a process and at the disk; the largest values stay. */
    void look(final long pid) throws IOException {
        this.memory = Math.max(this.memory, used(pid));
        this.leastFree = Math.min(this.leastFree, this.freeDisk());
    }

    long freeDisk() throws IOException {
        return Files.getFileStore(this.folder).getUsableSpace() / MEGABYTE;
    }

    /** The largest values so far. Other programs on the same disk count, too. */
    @Override
    public String toString() {
        return "at most " + this.memory + " MB of memory and " + (this.freeAtStart - this.leastFree) + " MB of disk, "
                + this.leastFree + " MB of disk stayed free";
    }

    /** The memory a process holds; the largest it held so far where the system knows it, 0 where it tells nothing. */
    static long used(final long pid) throws IOException {
        return kilobytes(SYSTEM.resolve(Long.toString(pid)).resolve("status"), "VmHWM") / KILOBYTES;
    }

    /** The memory that new programs could get. */
    static long freeMemory() throws IOException {
        final long told = kilobytes(SYSTEM.resolve("meminfo"), "MemAvailable") / KILOBYTES;
        if (told > 0) {
            return told;
        }
        return ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class)
                        .getFreeMemorySize()
                / MEGABYTE;
    }

    private static long kilobytes(final Path file, final String name) throws IOException {
        try {
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.startsWith(name + ":")) {
                    return Long.parseLong(line.substring(name.length() + 1)
                            .toLowerCase(Locale.ROOT)
                            .replace("kb", "")
                            .strip());
                }
            }
        } catch (final NoSuchFileException e) {
            // Another system, or the process has ended meanwhile: nothing is known.
            return 0;
        }
        return 0;
    }
}
