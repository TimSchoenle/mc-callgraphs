package de.timscho.mccallgraphs.finish;

import de.timscho.mccallgraphs.checks.LeakCheck;
import de.timscho.mccallgraphs.packer.FileFact;
import de.timscho.mccallgraphs.packer.FrontEnd;
import de.timscho.mccallgraphs.packer.NumbersForm;
import de.timscho.mccallgraphs.packer.PackException;
import de.timscho.mccallgraphs.packer.PinnedFiles;
import de.timscho.mccallgraphs.rules.RuleAnswer;
import de.timscho.mccallgraphs.store.GraphName;
import de.timscho.mccallgraphs.store.ReleaseList;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * The command line that packs a finished run, {@code pack <folder>}, and that makes the folder of its release,
 * {@code release <folder> <name of the graph>}. Return codes: 0 good, 1 red, 2 wrong use.
 *
 * <p>The console gets counts, checksums and verdicts only, in lines that begin with {@code public:}. Faults may name
 * parts of the game, so they go into the file {@code faults.txt} in the folder of the run. The results are the
 * folders {@code pack} and {@code release} there, which exist only if all went well. Every file in {@code release} may
 * be handed on, and nothing else of a run.
 */
public final class FinishCommand {
    static final int GOOD = 0;
    static final int RED = 1;
    static final int WRONG_USE = 2;

    static final String PACK = "pack";
    static final String UNFINISHED = "pack.unfinished";
    static final String STORED = "stored";
    static final String PUBLISHED = "published";

    static final String LEAK_CHECK = "leak-check.tsv";
    static final String RELEASE = "release";

    private static final int WORDS_OF_RELEASE = 3;

    /** What the solver's reading of the class files needs; it is a process of its own. */
    private static final int FRONT_END_MEGABYTES = 2200;

    private final Path module;
    private final PrintStream console;
    private final Path solverAddresses;
    private String step = PACK;

    FinishCommand(final Path module, final Path solverAddresses, final PrintStream console) {
        this.module = module;
        this.console = console;
        this.solverAddresses = solverAddresses;
    }

    /**
     * Packs one run, or makes the folder of its release.
     *
     * @param arguments the step, the folder of the run, and for a release the name of the graph
     */
    public static void main(final String[] arguments) {
        final Path module = Path.of(System.getProperty("mccallgraphs.module", "solve"));
        final Path addresses = Path.of(System.getProperty("mccallgraphs.solverAddresses", "solver-addresses.tsv"));
        System.exit(new FinishCommand(module, addresses, System.out).run(List.of(arguments)));
    }

    int run(final List<String> words) {
        final boolean isRelease =
                words.size() == WORDS_OF_RELEASE && words.getFirst().equals(RELEASE);
        if (!isRelease && (words.size() != 2 || !words.getFirst().equals(PACK))) {
            this.console.println("usage: pack <folder of a checked run>");
            this.console.println("       release <folder of a packed run> <name of the graph, such as client-26.3-1>");
            return WRONG_USE;
        }
        this.step = words.getFirst();
        final Path folder;
        try {
            folder = Path.of(words.get(1)).toAbsolutePath().normalize();
        } catch (final InvalidPathException e) {
            this.say("this system has no folder of that name; on Linux a name with letters outside English needs a"
                    + " language that has them, such as LC_ALL=C.UTF-8");
            return WRONG_USE;
        }
        try {
            Files.deleteIfExists(folder.resolve("faults.txt"));
            if (isRelease) {
                this.release(folder, GraphName.of(words.getLast()));
            } else {
                this.pack(folder);
            }
            this.say("GREEN");
            return GOOD;
        } catch (final PackException e) {
            return this.red(folder, e.code().name(), e);
        } catch (final IOException e) {
            return this.red(folder, "RUN", e);
        }
    }

    /** Everybody may read the kind of a fault, but not its text. */
    private int red(final Path folder, final String kind, final Exception fault) {
        try {
            Files.writeString(folder.resolve("faults.txt"), this.step + "\n" + fault + "\n");
            this.say("RED, 1 fault of the kind " + kind + ", see faults.txt in the run's folder");
        } catch (final IOException e) {
            this.say("RED, and faults.txt cannot be written: " + e.getClass().getSimpleName());
        }
        return RED;
    }

    private void pack(final Path folder) throws IOException, PackException {
        if (!ZoneId.systemDefault().equals(ZoneId.of("UTC"))) {
            throw new IOException("every program of a run must be started with -Duser.timezone=UTC");
        }
        // The checks write the recipe last and only if nothing is red.
        if (!Files.isRegularFile(folder.resolve("recipe.tsv"))) {
            throw new IOException("the run is not checked, or a check was red");
        }
        if (Files.exists(folder.resolve(PACK))) {
            throw new IOException("the run is packed already");
        }
        final RunCommand command = RunCommand.read(folder.resolve("start").resolve("command.txt"));
        final Path unfinished = folder.resolve(UNFINISHED);
        delete(unfinished);
        final Path work = Files.createDirectories(unfinished.resolve("work"));
        final Path stored = unfinished.resolve(STORED);
        for (final RuleAnswer answer : new StoredGraph(folder, command, stored).make(unfinished.resolve("rules.txt"))) {
            this.say("rule " + answer.rule() + ": " + answer.rows().size() + " rows, code " + answer.code());
        }
        this.say("the stored graph", files(stored));

        final Path published = unfinished.resolve(PUBLISHED);
        NumbersForm.write(stored, pinned(command), frontEnd(command), published, work);
        this.say("the published form", files(published));

        final List<Path> pinned = new ArrayList<>(
                command.libraries().stream().map(RunCommand.Library::jar).toList());
        pinned.add(command.program());
        pinned.add(command.runtime());
        final Path report = unfinished.resolve(LEAK_CHECK);
        if (!LeakCheck.isClean(published, pinned, this.publicNames(command.version()), report)) {
            throw new IOException("the leak check is red");
        }
        this.say("leak check green");
        delete(work);
        Files.move(unfinished, folder.resolve(PACK));
    }

    private void release(final Path folder, final GraphName graph) throws IOException, PackException {
        if (Files.exists(folder.resolve(RELEASE))) {
            throw new IOException("the release is made already");
        }
        this.requireSameGraph(folder);
        final Path unfinished = folder.resolve("release.unfinished");
        delete(unfinished);
        final List<FileFact> files = new ReleaseFolder(
                        folder, this.module.resolveSibling(""), Files.createDirectory(unfinished))
                .fill(graph, this.solverAddresses);
        Files.move(unfinished, folder.resolve(RELEASE));
        this.say("the release", files);
        final FileFact list = files.stream()
                .filter(file -> file.file().equals(ReleaseList.FILE))
                .findFirst()
                .orElseThrow();
        this.say("the row for a lock file:");
        this.say(graph + "\t" + list.bytes() + "\t" + list.sha256());
    }

    /** Makes the graph again, as everybody does who takes the release. It is refused if one byte of its files differs. */
    private void requireSameGraph(final Path folder) throws IOException, PackException {
        final RunCommand command = RunCommand.read(folder.resolve("start").resolve("command.txt"));
        final Path again = folder.resolve("again");
        delete(again);
        final int files = NumbersForm.rebuild(
                        folder.resolve(PACK).resolve(PUBLISHED),
                        pinned(command),
                        frontEnd(command),
                        again.resolve(STORED),
                        Files.createDirectories(again.resolve("work")))
                .files()
                .size();
        delete(again);
        this.say("the graph was made again from its published form: " + files + " files");
    }

    private static PinnedFiles pinned(final RunCommand command) {
        return new PinnedFiles(
                command.program(),
                command.libraries().stream().map(RunCommand.Library::jar).toList(),
                command.runtime());
    }

    private static FrontEnd frontEnd(final RunCommand command) {
        return new FrontEnd(
                Path.of(System.getProperty("java.home"), "bin", "java"), command.solver(), FRONT_END_MEGABYTES);
    }

    /** Files of this repository that name public libraries. */
    private List<Path> publicNames(final String version) {
        final Path gradle = this.module.resolveSibling("gradle");
        return List.of(
                this.module.resolve("versions").resolve(version).resolve("inputs.tsv"),
                gradle.resolve("verification-metadata.xml"),
                gradle.resolve("libs.versions.toml"));
    }

    private void say(final String text) {
        this.console.println("public: " + this.step + ": " + text);
    }

    private void say(final String what, final List<FileFact> files) {
        for (final FileFact file : files) {
            this.say(file.file() + "\t" + file.bytes() + "\t" + file.sha256());
        }
        this.say(what + ": " + files.size() + " files, "
                + files.stream().mapToLong(FileFact::bytes).sum() + " bytes");
    }

    private static List<FileFact> files(final Path folder) throws IOException {
        final List<Path> paths;
        try (Stream<Path> all = Files.list(folder)) {
            paths = all.sorted().toList();
        }
        final List<FileFact> facts = new ArrayList<>();
        for (final Path path : paths) {
            facts.add(Sums.fact(path, String.valueOf(path.getFileName())));
        }
        return facts;
    }

    private static void delete(final Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return;
        }
        final List<Path> all;
        try (Stream<Path> walk = Files.walk(folder)) {
            all = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (final Path one : all) {
            Files.delete(one);
        }
    }
}
