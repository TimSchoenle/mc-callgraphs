package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.solve.RunAccess;
import de.timscho.mccallgraphs.solve.UtcZone;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Writes everything one run is told, and checks it before the run may start. */
final class SolveStart {

    private static final Pattern HEAP = Pattern.compile("[1-9][0-9]*g");
    private static final int COLLECTOR_THREADS = 6;
    private static final String SCOPES = "scopes.txt";

    /** The files with one method of the game each, in the order the run takes them. */
    private static final List<String> GETTERS = List.of("server-getter.txt", "client-side-getter.txt");

    /** Variables whose content a virtual machine would take beside the command. */
    private static final List<String> FOREIGN =
            List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH");

    private final Repository repository;
    private final RunFolder folder;
    private final GameFiles files;
    private final List<String> report = new ArrayList<>();

    private SolveStart(final Repository repository, final RunFolder folder, final GameFiles files) {
        this.repository = repository;
        this.folder = folder;
        this.files = files;
    }

    /**
     * Writes the start of a run into its folder.
     *
     * @param repository the files of the repository
     * @param folder the run's folder, which must not hold a start yet
     * @param files the files of the game
     * @param heap the heap of the analysis, such as {@code 12g}
     * @param environment the variables of this process
     * @return what was written and checked, as counts and checksums
     * @throws RefusedException if anything is not as it must be
     */
    static List<String> write(
            final Repository repository,
            final RunFolder folder,
            final GameFiles files,
            final String heap,
            final Map<String, String> environment)
            throws IOException, RefusedException {
        if (Files.exists(folder.start())) {
            throw new RefusedException(Fault.Kind.USE, "the folder holds a start already");
        }
        if (!HEAP.matcher(heap).matches()) {
            throw new RefusedException(Fault.Kind.USE, "no heap in whole gigabytes, such as 12g: " + heap);
        }
        final List<String> foreign =
                FOREIGN.stream().filter(environment::containsKey).toList();
        if (!foreign.isEmpty()) {
            throw new RefusedException(Fault.Kind.ENVIRONMENT, "the analysis would take the content of " + foreign);
        }
        final SolveStart start = new SolveStart(repository, folder, files);
        final RunProfile profile = start.settings();
        final List<LibraryNotes.Seen> libraries = start.notes();
        start.fieldWriters(profile, libraries);
        start.natives(libraries);
        start.writeSettings(profile);
        Table.write(folder.held(), MissingClasses.held(files));
        start.command(heap, profile);
        Table.write(folder.report(), start.report);
        return List.copyOf(start.report);
    }

    private RunProfile settings() throws IOException, RefusedException {
        final RunProfile profile = RunProfile.read(this.repository.commonProfile());
        final List<Setting> settings = this.repository.settings();
        for (final Setting setting : settings) {
            profile.apply(setting);
        }
        LibraryNotes.copy(this.repository.libraryNotes(), this.folder.libraryData());
        final Set<String> program = GameFiles.classes(this.files.program());
        final Set<String> client = GameFiles.classes(this.files.client());
        for (final Map.Entry<String, String> list : new TreeMap<>(Repository.LISTS).entrySet()) {
            final ContainerList lines =
                    ContainerList.of(list.getKey(), this.repository.list(list.getKey()), program, client);
            final String name = lines.write(this.folder.libraryData().resolve(list.getKey()));
            profile.set(list.getValue(), "{libraries}/" + list.getKey() + "/" + name);
            this.report.add(list.getKey() + ": " + lines.kept().size() + " lines, " + lines.left() + " left out");
        }
        this.trial(profile);
        for (final String getter : GETTERS) {
            final List<String> lines = profile.isEmpty(getter) ? List.of() : Table.lines(this.repository.file(getter));
            Table.write(this.folder.start().resolve(getter), lines);
        }
        Files.copy(this.repository.file(SCOPES), this.folder.start().resolve(SCOPES));
        Files.createFile(this.folder.start().resolve("roots.txt"));
        this.report.add("settings: " + settings.size() + " changes of the common ones");
        this.report.add("classes of the program: " + program.size());
        return profile;
    }

    /** After the lists, so that a trial can leave them out, too. */
    private void trial(final RunProfile profile) throws IOException, RefusedException {
        final List<Setting> settings = this.repository.trialSettings();
        for (final Setting setting : settings) {
            profile.apply(setting);
        }
        if (this.repository.trial().isPresent()) {
            Table.write(this.folder.trial(), List.of(this.repository.trial().get()));
            this.report.add("a trial with " + settings.size() + " changes, its graph is for comparing only");
        }
    }

    private void writeSettings(final RunProfile profile) throws IOException {
        final String text = profile.text();
        Files.writeString(this.folder.profile(), text);
        this.report.add("settings of the run: SHA-256 " + Digests.of(text));
    }

    /**
     * Switches the rule about the annotation objects off if something could write their fields. Then the graph gets wider and
     * stays right.
     */
    private void fieldWriters(final RunProfile profile, final List<LibraryNotes.Seen> libraries) throws IOException {
        final List<Path> jars = new ArrayList<>(List.of(this.files.program()));
        libraries.forEach(library -> jars.add(library.view()));
        final List<String> ways = FieldWriters.of(jars, this.folder.inputs().resolve(GameFiles.VERSION));
        Table.write(this.folder.fieldWriters(), ways);
        final boolean on = Boolean.parseBoolean(profile.options().get(FieldWriters.OPTION));
        if (on && !ways.isEmpty()) {
            profile.set(FieldWriters.OPTION, "false");
        }
        this.report.add("ways to write a private field of Java's annotation objects: " + ways.size()
                + "; the rule that rests on it is " + (on && ways.isEmpty() ? "on" : "off"));
    }

    /** Native code could call any method of an object it gets. Who may get one of the game is found here, and judged after the run. */
    private void natives(final List<LibraryNotes.Seen> libraries) throws IOException {
        final SortedMap<String, OpenNatives.Reason> found = OpenNatives.of(
                this.files.program(), libraries, this.folder.libraryData(), RunAccess.registeringMethods());
        Table.write(this.folder.natives(), OpenNatives.lines(found));
        this.report.add(
                "native methods with a parameter no rule covers: " + found.size() + "; " + OpenNatives.said(found));
    }

    private List<LibraryNotes.Seen> notes() throws IOException, RefusedException {
        final List<LibraryNotes.Seen> seen = new ArrayList<>();
        final Path views = this.folder.views();
        for (final Library library : this.files.libraries()) {
            seen.add(LibraryNotes.Seen.of(library, views.resolve(Integer.toString(seen.size()))));
        }
        final List<String> written = LibraryNotes.complete(this.folder.libraryData(), seen);
        final List<String> unread = LibraryNotes.unread(this.folder.libraryData(), seen);
        Table.write(this.folder.unread(), unread);
        final Path modules = this.files.runtime().resolve("lib").resolve("modules");
        final int right = NotesCheck.check(this.folder.libraryData(), seen, modules, this.files.program());
        final long classless =
                seen.stream().filter(one -> one.classes().isEmpty()).count();
        this.report.add("libraries: " + seen.size() + ", without a class " + classless
                + ", note written by the program " + written.size() + ", not read " + unread.size());
        this.report.add("checksums in the notes: " + right + " right, 0 wrong");
        return List.copyOf(seen);
    }

    private void command(final String heap, final RunProfile profile) throws IOException, RefusedException {
        final Path solver = SolverJars.own();
        final List<Path> classPath = SolverJars.ofThisProgram();
        final List<String> command = new ArrayList<>(List.of(
                UtcZone.ARGUMENT,
                "-Xmx" + heap,
                "-Xms" + heap,
                "-Xmn2g",
                "-XX:+AlwaysPreTouch",
                "-XX:+UseCompactObjectHeaders",
                "-XX:+ExitOnOutOfMemoryError",
                "-XX:+UseParallelGC",
                "-XX:MarkSweepDeadRatio=0",
                "-XX:ParallelGCThreads="
                        + Math.min(COLLECTOR_THREADS, Runtime.getRuntime().availableProcessors()),
                "-Xlog:gc:file=" + this.folder.collections() + ":uptime"));
        command.addAll(RunAccess.properties(
                this.repository.version(), this.files.runtime(), this.folder.libraryData(), this.folder.root()));
        command.add(RunAccess.runId(this.identity(classPath)));
        command.add("-cp");
        command.add(classPath.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator)));
        command.add(RunAccess.MAIN);
        command.add("run");
        command.add(this.folder.graph().toString());
        command.add(this.folder.root().resolve("work").toString());
        command.add(this.files.program().toString());
        command.add(solver.toString());
        command.add(this.folder.profile().toString());
        command.add("full");
        command.add(this.folder.start().resolve("roots.txt").toString());
        command.add(this.folder.start().resolve(SCOPES).toString());
        for (final String getter : GETTERS) {
            command.add(this.folder.start().resolve(getter).toString());
        }
        command.add(Integer.toString(RunAccess.JAVA));
        for (final Library library : this.files.libraries()) {
            command.add("lib|" + library.coordinate() + "/" + library.file() + "|" + library.jar());
        }
        for (final Path jar : classPath) {
            if (!jar.equals(solver)) {
                command.add("taie|" + jar.getFileName() + "|" + jar);
            }
        }
        Table.write(
                this.folder.command(), command.stream().map(SolveStart::quoted).toList());
        RecipeWriter.plan(this.repository, this.folder, heap, profile, classPath, command);
    }

    /** What this run is: the checksum over everything it reads and is told. */
    private String identity(final List<Path> classPath) throws IOException {
        final List<String> lines = new ArrayList<>();
        final List<Path> read = new ArrayList<>(List.of(
                this.files.program(), this.files.runtime().resolve("lib").resolve("modules"), this.folder.profile()));
        this.files.libraries().forEach(library -> read.add(library.jar()));
        read.addAll(classPath);
        for (final Path file : read) {
            lines.add(file.getFileName() + " " + Digests.of(file));
        }
        lines.addAll(this.report);
        final String identity = Digests.of(String.join("\n", lines));
        this.report.add("run: " + identity);
        return identity;
    }

    /** An argument as a virtual machine reads it from a file. */
    private static String quoted(final String argument) {
        return '"' + argument.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
