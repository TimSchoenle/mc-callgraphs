package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * The process that runs the analysis, and the one who watches it.
 *
 * <p>Its output goes into a file, as it names classes and methods of the game. The watcher prints counts only. It ends
 * the run when its time is over and when the analysis reads other classes than it should.
 */
final class SolveProcess {

    private static final Duration LOOK = Duration.ofSeconds(10);
    private static final Duration LOOK_AT_THE_BEGINNING = Duration.ofSeconds(1);
    private static final int LOOKS_PER_LINE = 30;
    private static final Duration FAREWELL = Duration.ofSeconds(30);

    private final RunFolder folder;
    private final Duration limit;
    private final Optional<String> world;
    private final PublicLog console;

    /**
     * A run that is ready to start.
     *
     * @param folder the run's folder with the written command
     * @param limit the longest time the run may take
     * @param world what the analysis must say about the classes it reads, if that is known
     * @param console where the counts go
     */
    SolveProcess(final RunFolder folder, final Duration limit, final Optional<String> world, final PublicLog console) {
        this.folder = folder;
        this.limit = limit;
        this.world = world;
        this.console = console;
    }

    /**
     * Runs the analysis until it works on the calls, and ends it there.
     *
     * @throws RefusedException if it ended before
     */
    void begin() throws IOException, InterruptedException, RefusedException {
        final long start = System.nanoTime();
        final Process process = this.launch();
        final Progress progress = new Progress(this.folder.log());
        long most = 0;
        try {
            while (!progress.hasBegun() && !process.waitFor(LOOK_AT_THE_BEGINNING.toSeconds(), TimeUnit.SECONDS)) {
                progress.update();
                most = Math.max(most, Budget.used(process.pid()));
                this.judge(progress, Duration.ofNanos(System.nanoTime() - start));
            }
            progress.update();
            this.judge(progress, Duration.ZERO);
        } finally {
            end(process);
        }
        if (!progress.hasBegun()) {
            throw this.brokenOff("begin", process.exitValue());
        }
        final long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
        final String memory = most == 0 ? "" : ", process " + most + " MB"; // measured on Linux only
        this.console.say("begin: the analysis has read everything it is told, ended after " + seconds + " s" + memory);
    }

    /** Says in public what may be said of the cause, as nobody can read the log of a run on GitHub. */
    private RefusedException brokenOff(final String step, final int code) throws IOException {
        this.console.say(step + ": the analysis ended with code " + code + ", " + BreakOff.in(this.folder.log()));
        return new RefusedException(Fault.Kind.ANALYSIS, "the analysis ended with code " + code + ", see run.log");
    }

    private Process launch() throws IOException, RefusedException {
        if (Files.exists(this.folder.log())) {
            throw new RefusedException(Fault.Kind.USE, "the folder holds a run already");
        }
        final Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        final Process process = new ProcessBuilder(List.of(java.toString(), "@" + this.folder.command()))
                .directory(this.folder.root().toFile())
                .redirectErrorStream(true)
                .redirectOutput(this.folder.log().toFile())
                .start();
        process.getOutputStream().close();
        return process;
    }

    /**
     * Runs the analysis to its end.
     *
     * @throws RefusedException if it did not end by itself and well
     */
    void run() throws IOException, InterruptedException, RefusedException {
        final Budget budget = new Budget(this.folder.root());
        final long start = System.nanoTime();
        final Process process = this.launch();
        try {
            this.watch(process, start, budget);
        } finally {
            end(process);
        }
        if (process.exitValue() != 0) {
            throw this.brokenOff("solve", process.exitValue());
        }
        final boolean isFolded = Files.size(this.folder.start().resolve("client-side-getter.txt")) > 0;
        final int folded = RunAccess.writeFoldedCalls(
                this.folder.root(), this.folder.inputs().resolve(GameFiles.CLIENT), isFolded);
        this.console.say("solve: calls taken out by the fold: " + folded);
        ResultFiles.write(this.folder);
        final long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
        final String line = "ended well after " + seconds + " s, " + budget;
        Files.writeString(this.folder.ended(), line + "\n");
        this.console.say("solve: " + line);
    }

    private void watch(final Process process, final long start, final Budget budget)
            throws IOException, InterruptedException, RefusedException {
        final Progress progress = new Progress(this.folder.log());
        Files.writeString(this.folder.memory(), "# seconds\tprocess MB\tfree memory MB\tfree disk MB\n");
        for (int look = 1; !process.waitFor(LOOK.toSeconds(), TimeUnit.SECONDS); look++) {
            progress.update();
            final Duration taken = Duration.ofNanos(System.nanoTime() - start);
            budget.look(process.pid());
            final long used = Budget.used(process.pid());
            final long free = Budget.freeMemory();
            Files.writeString(
                    this.folder.memory(),
                    taken.toSeconds() + "\t" + used + "\t" + free + "\t" + budget.freeDisk() + "\n",
                    StandardOpenOption.APPEND);
            if (look % LOOKS_PER_LINE == 0) {
                this.console.say("solve: " + taken.toMinutes() + " min, " + progress.state() + ", process " + used
                        + " MB, free " + free + " MB");
            }
            this.judge(progress, taken);
        }
        progress.update();
        this.judge(progress, Duration.ZERO);
    }

    private void judge(final Progress progress, final Duration taken) throws RefusedException {
        if (taken.compareTo(this.limit) > 0) {
            throw new RefusedException(Fault.Kind.ANALYSIS, "the time is over: " + this.limit.toMinutes() + " minutes");
        }
        if (this.world.isPresent()
                && progress.world().isPresent()
                && !progress.world().equals(this.world)) {
            throw new RefusedException(
                    Fault.Kind.ANALYSIS,
                    "the analysis reads " + progress.world().get() + ", it must be " + this.world.get());
        }
    }

    private static void end(final Process process) throws InterruptedException {
        if (!process.isAlive()) {
            return;
        }
        process.destroy();
        if (!process.waitFor(FAREWELL.toSeconds(), TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
        }
    }
}
