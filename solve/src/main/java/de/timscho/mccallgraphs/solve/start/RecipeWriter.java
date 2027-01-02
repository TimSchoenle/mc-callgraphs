package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Checksum;
import de.timscho.mccallgraphs.solve.ArchiveEntries;
import de.timscho.mccallgraphs.solve.start.Recipe.Part;
import de.timscho.mccallgraphs.solve.start.Recipe.Row;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Writes the recipe of a run from what the run was told and what it left. */
final class RecipeWriter {

    private static final Pattern THREADS = Pattern.compile("-XX:ParallelGCThreads=(\\d+)");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");

    private final Repository repository;
    private final RunFolder folder;
    private final List<Row> rows = new ArrayList<>();

    private RecipeWriter(final Repository repository, final RunFolder folder) {
        this.repository = repository;
        this.folder = folder;
    }

    /**
     * Writes everything that is known before the run.
     *
     * @param heap the heap of the analysis
     * @param profile the settings of the run
     * @param classPath the jars of the solver
     * @param command the arguments of the run's process
     */
    static void plan(
            final Repository repository,
            final RunFolder folder,
            final String heap,
            final RunProfile profile,
            final List<Path> classPath,
            final List<String> command)
            throws IOException, RefusedException {
        final RecipeWriter writer = new RecipeWriter(repository, folder);
        writer.head(heap);
        writer.inputs();
        writer.solver(classPath);
        profile.options().forEach((name, value) -> writer.rows.add(Row.value(Part.OPTION, name, value)));
        writer.files();
        writer.command(classPath, command);
        Table.write(folder.plan(), writer.rows.stream().map(Row::toString).toList());
    }

    /**
     * Writes the whole recipe of a run that ended well, and the file with the files of ours it names.
     *
     * @param calls the checksum over all calls
     * @param checks what the checks of the run found
     */
    static Recipe finish(
            final Repository repository, final RunFolder folder, final String calls, final List<RunChecks.Row> checks)
            throws IOException, RefusedException {
        final List<Row> rows = new ArrayList<>(Recipe.rows(folder.plan()));
        rows.add(Row.value(Part.RESULT, "calls", calls));
        for (final String line : Table.lines(folder.graph().resolve("summary.txt"))) {
            final int space = line.lastIndexOf(' ');
            rows.add(Row.value(Part.RESULT, line.substring(0, space), line.substring(space + 1)));
        }
        for (final RunChecks.Row check : checks) {
            rows.add(Row.value(
                    Part.RESULT, "check " + check.name(), check.verdict().name()));
        }
        rows.add(Row.value(Part.MACHINE, "run", Table.lines(folder.ended()).getFirst()));
        rows.add(Row.value(
                Part.MACHINE,
                "processors",
                Integer.toString(Runtime.getRuntime().availableProcessors())));
        final Recipe recipe = new Recipe(rows);
        recipe.write(folder.recipe());
        pack(repository, folder, recipe);
        return recipe;
    }

    /** One file with all files of ours that the recipe names. The same files always give the same bytes. */
    private static void pack(final Repository repository, final RunFolder folder, final Recipe recipe)
            throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(folder.recipeFiles()))) {
            zip.setMethod(ZipOutputStream.STORED);
            for (final Row row : recipe.rows()) {
                if (row.part() != Part.FILE) {
                    continue;
                }
                final byte[] content = Files.readAllBytes(fileOf(repository, folder, row.name()));
                final CRC32 sum = new CRC32();
                sum.update(content);
                final ZipEntry entry = ArchiveEntries.named(row.name());
                entry.setSize(content.length);
                entry.setCrc(sum.getValue());
                zip.putNextEntry(entry);
                zip.write(content);
                zip.closeEntry();
            }
        }
    }

    private void head(final String heap) throws IOException, RefusedException {
        this.rows.add(Row.value(Part.RECIPE, "form", Recipe.FORM));
        this.rows.add(Row.value(Part.RECIPE, "game", this.repository.version()));
        this.rows.add(Row.value(Part.RECIPE, "side", this.repository.side().word()));
        this.rows.add(Row.value(Part.RECIPE, "heap", heap));
        final SolverRuntime java = SolverRuntime.require(this.repository.solverJava());
        this.rows.add(new Row(
                Part.JAVA,
                "solver",
                java.vendor() + " " + java.version(),
                java.size(),
                "-",
                java.sha256(),
                java.address()));
        final Path reader = SolverRuntime.reader();
        this.rows.add(new Row(
                Part.JAVA,
                String.valueOf(reader.getFileName()),
                "out of the Java of the solver, " + java.version(),
                Long.toString(Files.size(reader)),
                "-",
                Digests.of(reader),
                java.address()));
        this.rows.add(source("mc-callgraphs", "mccallgraphs.commit"));
        this.rows.add(source("Tai-e", "mccallgraphs.taie"));
    }

    /** A repository with the commit that was used; a system property names the commit. */
    private static Row source(final String repository, final String property) throws RefusedException {
        final String commit = System.getProperty(property, "");
        if (!COMMIT.matcher(commit).matches()) {
            throw new RefusedException(Fault.Kind.SOLVER, "no commit in " + property + ": '" + commit + "'");
        }
        return new Row(Part.SOURCE, repository, commit, "-", "-", "-", "https://github.com/TimSchoenle/" + repository);
    }

    private void inputs() throws IOException, RefusedException {
        for (final InputFile file : this.repository.inputs()) {
            if (!file.isFor(this.repository.side())) {
                continue;
            }
            this.rows.add(new Row(
                    Part.INPUT,
                    file.role().name() + " " + file.name(),
                    "-",
                    Long.toString(file.wanted().size()),
                    checksum(file, Checksum.Algorithm.SHA_1),
                    checksum(file, Checksum.Algorithm.SHA_256),
                    file.wanted().address().toString()));
        }
    }

    private static String checksum(final InputFile file, final Checksum.Algorithm algorithm) {
        return file.wanted().checksums().stream()
                .filter(one -> one.algorithm() == algorithm)
                .map(Checksum::value)
                .findFirst()
                .orElse("-");
    }

    private void solver(final List<Path> classPath) throws IOException {
        for (final Path jar : classPath) {
            this.rows.add(Row.file(Part.SOLVER, String.valueOf(jar.getFileName()), jar));
        }
    }

    /** What the run was told in files: its settings, lists and notes, and the page of the premises it rests on. */
    private void files() throws IOException {
        final List<Path> files;
        try (Stream<Path> walk = Files.walk(this.folder.start())) {
            files = walk.filter(Files::isRegularFile)
                    .filter(file -> !file.startsWith(this.folder.views()) && !file.equals(this.folder.command()))
                    .sorted(Comparator.comparing(file -> name(this.folder.start(), file)))
                    .toList();
        }
        for (final Path file : files) {
            final String name = name(this.folder.start(), file);
            this.rows.add(Row.file(Part.FILE, name, file));
        }
        this.rows.add(Row.file(Part.FILE, Repository.PREMISES, this.repository.premises()));
    }

    /** The name of a file below a folder, the same on every system. */
    private static String name(final Path folder, final Path file) {
        return folder.relativize(file).toString().replace('\\', '/');
    }

    private static Path fileOf(final Repository repository, final RunFolder folder, final String name) {
        return name.equals(Repository.PREMISES)
                ? repository.premises()
                : folder.start().resolve(name);
    }

    /** The arguments without a place of this machine. */
    private void command(final List<Path> classPath, final List<String> command) {
        Optional<String> threads = Optional.empty();
        int number = 0;
        for (final String argument : command) {
            final Matcher matcher = THREADS.matcher(argument);
            String said = argument;
            if (matcher.matches()) {
                threads = Optional.of(matcher.group(1));
                said = "-XX:ParallelGCThreads={threads}";
            }
            for (final Path jar : classPath) {
                said = said.replace(jar.toString(), "{solver}/" + jar.getFileName());
            }
            said = said.replace(this.folder.root().toString(), "{run}")
                    .replace('\\', '/')
                    .replace(File.pathSeparator, ":");
            number++;
            this.rows.add(Row.value(Part.COMMAND, String.format(Locale.ROOT, "%03d", number), said));
        }
        this.rows.add(Row.value(Part.MACHINE, "collector threads", threads.orElse("-")));
    }
}
