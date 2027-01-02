package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.FetchException;
import de.timscho.mccallgraphs.fetch.Fetcher;
import de.timscho.mccallgraphs.solve.UtcZone;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The command line of a full run. Return codes: 0 good, 1 red, 2 wrong use, 3 not enough room on the disk,
 * 4 no accepted graph to compare with.
 *
 * <p>The console gets counts, checksums and verdicts only. Faults may name parts of the game, so they go into the file
 * {@code faults.txt} in the folder of the run.
 */
public final class SolveCommand {

    static final int GOOD = 0;
    static final int RED = 1;
    static final int WRONG_USE = 2;
    static final int NO_ROOM = 3;
    static final int NOTHING_ACCEPTED = 4;

    private static final int WORDS = 4;
    private static final Set<String> STEPS = Set.of("inputs", "start", "begin", "solve", "check", "accepted");
    private static final Set<String> STEPS_ON_A_RESULT = Set.of("sums", "digest");
    private static final String USAGE = """
            usage: files <version> <folder>
                   inputs|start|begin|solve|check|accepted <version> <client|server> <folder> [--heap 12g] [--minutes 330] [--trial <name>]
                   reproduce <recipe> <folder> [--minutes 330]
                   compare <folder> <folder>
                   sums <folder>
                   digest <folder>""";

    private final Path module;
    private final PublicLog console;

    SolveCommand(final Path module, final PublicLog console) {
        this.module = module;
        this.console = console;
    }

    /**
     * Runs one step.
     *
     * @param arguments the command line
     * @throws InterruptedException if this thread is interrupted
     */
    public static void main(final String[] arguments) throws InterruptedException {
        final Path module = Path.of(System.getProperty("mccallgraphs.module", "solve"));
        System.exit(new SolveCommand(module, new PublicLog(System.out)).run(List.of(arguments)));
    }

    /** What the options say. */
    private record Options(Optional<String> heap, Duration limit, Optional<String> trial) {

        private static final long MINUTES = 330;

        private static Options of(final List<String> words) throws RefusedException {
            Optional<String> heap = Optional.empty();
            Optional<String> trial = Optional.empty();
            long minutes = MINUTES;
            for (int index = 0; index < words.size(); index += 2) {
                if (index + 1 == words.size()) {
                    throw new RefusedException(Fault.Kind.USE, "no value for " + words.get(index));
                }
                final String value = words.get(index + 1);
                switch (words.get(index)) {
                    case "--heap" -> heap = Optional.of(value);
                    case "--minutes" -> minutes = minutes(value);
                    case "--trial" -> trial = Optional.of(value);
                    default -> throw new RefusedException(Fault.Kind.USE, "unknown option " + words.get(index));
                }
            }
            return new Options(heap, Duration.ofMinutes(minutes), trial);
        }

        private static long minutes(final String value) throws RefusedException {
            try {
                return Long.parseLong(value);
            } catch (final NumberFormatException e) {
                throw new RefusedException(Fault.Kind.USE, "no number of minutes: " + value);
            }
        }
    }

    /** What a command does in the folder of its run. */
    @FunctionalInterface
    private interface Work {
        boolean isGood()
                throws IOException, InterruptedException, RefusedException, NoRoomException, NothingAcceptedException;
    }

    /**
     * Runs one step.
     *
     * @return the return code
     */
    int run(final List<String> words) throws InterruptedException {
        final String step = words.isEmpty() ? "" : words.getFirst();
        final OptionalInt code = this.runWithoutSide(step, words);
        if (code.isPresent()) {
            return code.getAsInt();
        }
        if (STEPS.contains(step) && words.size() >= WORDS) {
            final RunFolder folder = new RunFolder(Path.of(words.get(3)));
            return this.guarded(step, folder, () -> this.step(words, folder));
        }
        this.console.say(USAGE);
        return WRONG_USE;
    }

    /** Runs a step whose words name no side of the game; empty if it is none. */
    private OptionalInt runWithoutSide(final String step, final List<String> words) throws InterruptedException {
        if (step.equals("compare") && words.size() == WORDS - 1) {
            final RunFolder one = new RunFolder(Path.of(words.get(1)));
            return OptionalInt.of(this.guarded(
                    step, one, () -> this.compare(one, new RunFolder(Path.of(words.get(2))))));
        }
        if (step.equals("files") && words.size() == WORDS - 1) {
            final RunFolder folder = new RunFolder(Path.of(words.get(2)));
            return OptionalInt.of(this.guarded(step, folder, () -> this.files(words.get(1), folder)));
        }
        if (STEPS_ON_A_RESULT.contains(step) && words.size() == 2) {
            final RunFolder folder = new RunFolder(Path.of(words.get(1)));
            return OptionalInt.of(this.guarded(step, folder, () -> this.stepOnAResult(step, folder)));
        }
        if (step.equals("reproduce") && words.size() >= WORDS - 1) {
            final RunFolder folder = new RunFolder(Path.of(words.get(2)));
            return OptionalInt.of(this.guarded(
                    step, folder, () -> this.reproduce(Path.of(words.get(1)), folder, words.subList(3, words.size()))));
        }
        return OptionalInt.empty();
    }

    private boolean step(final List<String> words, final RunFolder folder)
            throws IOException, InterruptedException, RefusedException, NoRoomException, NothingAcceptedException {
        final Options options = Options.of(words.subList(WORDS, words.size()));
        final Repository usual = Repository.of(this.module, words.get(1), Side.of(words.get(2)));
        final Repository repository =
                options.trial().isPresent() ? usual.with(options.trial().get()) : usual;
        final Steps steps = new Steps(repository, folder, options.heap().orElse("12g"), options.limit(), this.console);
        switch (words.getFirst()) {
            case "inputs" -> steps.inputs();
            case "start" -> steps.start();
            case "begin" -> {
                steps.start();
                steps.begin();
            }
            case "solve" -> {
                steps.start();
                steps.solve();
            }
            case "accepted" -> {
                return steps.accepted();
            }
            default -> {
                return steps.check();
            }
        }
        return true;
    }

    /** Writes down which files a version consists of, or compares them with what is written. */
    private boolean files(final String version, final RunFolder folder)
            throws IOException, InterruptedException, RefusedException {
        final Path place = Repository.folder(this.module, version);
        final Path cache = Files.createDirectories(folder.root().resolve("files"));
        this.console.say("files: " + new VersionInputs(new Fetcher(Set.of()), cache).make(place, version));
        return true;
    }

    private boolean stepOnAResult(final String step, final RunFolder folder)
            throws IOException, InterruptedException, RefusedException {
        return step.equals("sums") ? this.sums(folder) : this.digest(folder);
    }

    private boolean reproduce(final Path file, final RunFolder folder, final List<String> rest)
            throws IOException, InterruptedException, RefusedException, NoRoomException {
        final Options options = Options.of(rest);
        if (options.heap().isPresent() || options.trial().isPresent()) {
            throw new RefusedException(Fault.Kind.USE, "the heap stands in the recipe, and a trial has none");
        }
        final Recipe recipe = Recipe.read(file);
        final Repository repository = Repository.of(
                this.module,
                recipe.value(Recipe.Part.RECIPE, "game"),
                Side.of(recipe.value(Recipe.Part.RECIPE, "side")));
        final String heap = recipe.value(Recipe.Part.RECIPE, "heap");
        return new Steps(repository, folder, heap, options.limit(), this.console).reproduce(recipe);
    }

    private boolean compare(final RunFolder one, final RunFolder other) throws IOException, RefusedException {
        final String first = GraphCalls.checksum(one.graph());
        final String second = GraphCalls.checksum(other.graph());
        this.console.say("compare: " + first);
        this.console.say("compare: " + second);
        if (!first.equals(second)) {
            this.console.say("compare: different files " + GraphCalls.differences(one.graph(), other.graph()));
        }
        return first.equals(second);
    }

    /** Says what each file of a result holds, as a checksum that is the same on every machine. */
    private boolean sums(final RunFolder folder) throws IOException, RefusedException {
        ResultSums.of(folder).forEach(line -> this.console.say("sums: " + line));
        return true;
    }

    /** Says the digest of the flows, whose file depends on the order of the work and so has no checksum to compare. */
    private boolean digest(final RunFolder folder) throws IOException, InterruptedException, RefusedException {
        final DigestStep.Made made = DigestStep.run(folder);
        made.kinds().forEach(line -> this.console.say("digest of a kind: " + line));
        this.console.say("digest: " + made.digest());
        return true;
    }

    /** Does the work and says how it ended. */
    private int guarded(final String step, final RunFolder folder, final Work work) throws InterruptedException {
        try {
            Files.createDirectories(folder.root());
            Files.deleteIfExists(folder.faults());
            if (!UtcZone.isSet()) {
                throw new RefusedException(
                        Fault.Kind.ENVIRONMENT, "this program must be started with " + UtcZone.ARGUMENT);
            }
            final boolean good = work.isGood();
            this.console.say(step + ": " + (good ? "GREEN" : "RED"));
            return good ? GOOD : RED;
        } catch (final NoRoomException e) {
            this.console.say(step + ": RED, " + e.getMessage());
            return NO_ROOM;
        } catch (final NothingAcceptedException e) {
            this.console.say(step + ": NOT RUN, " + e.getMessage());
            return NOTHING_ACCEPTED;
        } catch (final RefusedException e) {
            return this.red(step, folder, e.faults());
        } catch (final FetchException e) {
            return this.red(step, folder, List.of(new Fault(Fault.Kind.DOWNLOAD, String.valueOf(e.getMessage()))));
        } catch (final IOException e) {
            return this.red(step, folder, List.of(new Fault(Fault.Kind.DISK, e.toString())));
        }
    }

    private int red(final String step, final RunFolder folder, final List<Fault> faults) {
        final List<String> lines = new ArrayList<>(List.of(step));
        faults.stream().map(Fault::text).forEach(lines::add);
        Fault.counts(faults).forEach(count -> this.console.say(step + ": " + count));
        try {
            Table.write(folder.faults(), lines);
            this.console.say(step + ": RED, " + faults.size() + " faults, see faults.txt in the run's folder");
        } catch (final IOException e) {
            this.console.say(step + ": RED, " + faults.size() + " faults, and faults.txt cannot be written: "
                    + e.getClass().getSimpleName());
        }
        return RED;
    }
}
