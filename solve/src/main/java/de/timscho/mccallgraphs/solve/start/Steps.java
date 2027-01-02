package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Fetcher;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** The steps of one run, each of which needs the one before it. */
final class Steps {

    /** A count of the graph without the name of a class. */
    private static final Pattern COUNT = Pattern.compile("[a-z -]+ [0-9]+");

    private final Repository repository;
    private final RunFolder folder;
    private final String heap;
    private final Duration limit;
    private final PublicLog console;

    Steps(
            final Repository repository,
            final RunFolder folder,
            final String heap,
            final Duration limit,
            final PublicLog console) {
        this.repository = repository;
        this.folder = folder;
        this.heap = heap;
        this.limit = limit;
        this.console = console;
    }

    /** Gets the files of the game and checks them. */
    GameFiles inputs() throws IOException, InterruptedException, RefusedException {
        final GameFiles files = GameFiles.fetch(
                new Fetcher(Set.of()), this.repository.inputs(), this.repository.side(), this.folder.inputs());
        files.requireOneMeaning();
        SolverRuntime.putReader(files.runtime());
        this.console.say("inputs: program, runtime and " + files.libraries().size()
                + " libraries are there, size and checksums right");
        return files;
    }

    /** Writes what the run is told and checks it; starts nothing. */
    void start() throws IOException, InterruptedException, RefusedException {
        final GameFiles files = this.inputs();
        SolveStart.write(this.repository, this.folder, files, this.heap, System.getenv())
                .forEach(line -> this.console.say("start: " + line));
    }

    /**
     * Lets the analysis read everything it is told, and ends it as soon as it works on the calls. It makes no graph.
     *
     * <p>The steps before it look at the files of a run with our own eyes. This one shows that the solver takes them.
     */
    void begin() throws IOException, InterruptedException, RefusedException {
        new SolveProcess(this.folder, this.limit, this.repository.world(), this.console).begin();
        delete(this.folder.views());
        delete(this.folder.root().resolve("work"));
    }

    /**
     * Runs the analysis on a written start.
     *
     * @throws NoRoomException if the disk cannot hold what it writes
     */
    void solve() throws IOException, InterruptedException, RefusedException, NoRoomException {
        final long free = new Budget(this.folder.root()).freeDisk();
        if (free < Budget.DISK) {
            throw new NoRoomException(free, Budget.DISK);
        }
        new SolveProcess(this.folder, this.limit, this.repository.world(), this.console).run();
        delete(this.folder.views());
        delete(this.folder.root().resolve("work"));
    }

    /**
     * Checks a finished run and, if nothing is red, writes its recipe. A trial gets none, so that nobody takes its graph for
     * one to use; the console gets its counts instead.
     *
     * @return whether nothing is red
     */
    boolean check() throws IOException, RefusedException {
        final List<RunChecks.Row> rows = RunChecks.run(this.repository, this.folder);
        rows.forEach(row -> this.console.say("check: " + row));
        final boolean green = rows.stream().noneMatch(row -> row.verdict() == RunChecks.Verdict.RED);
        if (this.repository.trial().isPresent()) {
            for (final String line : Table.lines(this.folder.graph().resolve("summary.txt"))) {
                if (COUNT.matcher(line).matches()) {
                    this.console.say("check: trial: " + line);
                }
            }
        } else if (green) {
            RecipeWriter.finish(this.repository, this.folder, GraphCalls.checksum(this.folder.graph()), rows);
        }
        return green;
    }

    /**
     * Makes a graph again and compares it with its recipe. What is known before the run is compared before the run.
     *
     * @return whether nothing differs
     */
    boolean reproduce(final Recipe wanted) throws IOException, InterruptedException, RefusedException, NoRoomException {
        this.start();
        final Set<Recipe.Part> known = EnumSet.complementOf(EnumSet.of(Recipe.Part.RESULT, Recipe.Part.MACHINE));
        require(wanted.differences(new Recipe(Recipe.rows(this.folder.plan())), known));
        this.console.say("reproduce: everything the run is told is as in the recipe");
        this.solve();
        if (!this.check()) {
            return false;
        }
        require(wanted.differences(
                Recipe.read(this.folder.recipe()), EnumSet.complementOf(EnumSet.of(Recipe.Part.MACHINE))));
        this.console.say("reproduce: exactly the same result as in the recipe");
        return true;
    }

    private static void require(final List<String> faults) throws RefusedException {
        if (!faults.isEmpty()) {
            throw new RefusedException(Fault.Kind.RECIPE, faults);
        }
    }

    private static void delete(final Path place) throws IOException {
        if (!Files.exists(place)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(place)) {
            for (final Path one : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(one);
            }
        }
    }
}
