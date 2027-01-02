package de.timscho.mccallgraphs.finish;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.ToolProvider;

/** Solves a small program together with the Java it runs on, and leaves the folder a real run leaves. */
final class SolvedProgram {
    static final String RUN = "ab".repeat(32);

    private static final String PACKAGE = "de.timscho.mccallgraphs.solve.";
    private static final String DUMP = PACKAGE + "CallGraphDump";

    private SolvedProgram() {}

    static void solve(final Path folder, final String source) throws IOException, InterruptedException {
        final Path work = Files.createDirectories(folder.resolve("work"));
        final Path program = jar(folder.resolve("inputs"), source);
        final String options = "cs:ci;implicit-entries:true;only-app:false;handle-invokedynamic:false;"
                + "reflection-inference:string-constant;reflection-members:true;call-hubs:true;copies-per-call-site:true;"
                + "pfg-plugin-flows:true;release-pointer-flow-graph:false;reflective-array-merge:2048;" + plugins();
        final Path runtime = Path.of(System.getProperty("java.home"));
        final Path log = work.resolve("solve.log");
        final Path arguments = lines(
                work.resolve("arguments"),
                Stream.of(
                                "-Duser.timezone=UTC",
                                "-Xmx2g",
                                "-Dmccallgraphs.release=fixture", // as in the tests of the solver
                                "-Dmccallgraphs.libraryCallbacks=",
                                "-Dtai.run=" + RUN,
                                "-Dtai.raw2=" + folder.resolve("raw2"),
                                "-Dtai.merged=" + folder.resolve("merged"),
                                "-cp",
                                System.getProperty("java.class.path"),
                                PACKAGE + "SmallRun",
                                folder.resolve("graph").toString(),
                                work.resolve("solve").toString(),
                                program.toString(),
                                options)
                        .map(SolvedProgram::quoted)
                        .toList());
        final Process solver = new ProcessBuilder(
                        runtime.resolve("bin").resolve("java").toString(), "@" + arguments)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        if (solver.waitFor() != 0) {
            throw new IOException("the solver failed: " + Files.readString(log));
        }
        // A run writes this list after the solve; nothing of this program is folded.
        Packed.write(folder.resolve("raw2").resolve("folded.txt.gz"), "# raw 3 folded " + RUN, "# end 0");
        lines(
                folder.resolve("graph").resolve("key.pending"),
                List.of(
                        "client " + Sums.of(program),
                        "client-java " + Runtime.version().feature(),
                        "format 6",
                        "options " + options));
        command(folder, program, runtime);
        Files.writeString(folder.resolve("recipe.tsv"), "checked");
        list(folder);
    }

    /** The plug-ins of a full run, with those that write the facts. */
    private static String plugins() throws IOException {
        final Properties profile = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("../solve/profiles/client.properties"))) {
            profile.load(in);
        }
        for (final String option :
                Objects.requireNonNull(profile.getProperty("options")).split(";", -1)) {
            if (option.startsWith("plugins:")) {
                return option.replace(PACKAGE + "NoServerPlugin,", "")
                        .replace(DUMP, PACKAGE + "RawMergedArrays," + PACKAGE + "RawFacts2," + DUMP);
            }
        }
        throw new IOException("the profile names no plug-ins");
    }

    private static Path jar(final Path folder, final String source) throws IOException {
        final Path classes = Files.createDirectories(folder.resolve("classes"));
        final Path file = Files.writeString(folder.resolve("Main.java"), source);
        if (ToolProvider.getSystemJavaCompiler()
                        .run(null, null, null, "-g:none", "-d", classes.toString(), file.toString())
                != 0) {
            throw new IOException("the small program does not compile");
        }
        final Path jar = folder.resolve("client.jar");
        final List<Path> all;
        try (Stream<Path> walk = Files.walk(classes)) {
            all = walk.filter(Files::isRegularFile).sorted().toList();
        }
        try (OutputStream out = Files.newOutputStream(jar);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            for (final Path one : all) {
                zip.putNextEntry(new ZipEntry(classes.relativize(one).toString().replace('\\', '/')));
                Files.copy(one, zip);
            }
        }
        return jar;
    }

    private static void command(final Path folder, final Path program, final Path runtime) throws IOException {
        Files.createDirectories(folder.resolve("start"));
        final String classPath = Stream.of(System.getProperty("java.class.path").split(File.pathSeparator, -1))
                .filter(one -> Files.exists(Path.of(one)))
                .reduce((one, other) -> one + File.pathSeparator + other)
                .orElseThrow();
        lines(
                folder.resolve("start").resolve("command.txt"),
                Stream.of(
                                "-Dmccallgraphs.jdkImage=" + runtime,
                                "-Dmccallgraphs.release=0.1",
                                "-Dtai.run=" + RUN,
                                "-cp",
                                classPath,
                                PACKAGE + "CallGraphRun",
                                "run",
                                folder.resolve("graph").toString(),
                                folder.resolve("work").toString(),
                                program.toString())
                        .map(SolvedProgram::quoted)
                        .toList());
    }

    /** Writes the list of the result as a run does at its end. */
    static void list(final Path folder) throws IOException {
        final List<String> rows = new ArrayList<>(List.of("# file\tbytes\tSHA-256"));
        for (final String name : List.of("graph", "merged", "raw2")) {
            final List<Path> files;
            try (Stream<Path> all = Files.walk(folder.resolve(name))) {
                files = all.filter(Files::isRegularFile).sorted().toList();
            }
            for (final Path file : files) {
                rows.add(folder.relativize(file).toString().replace('\\', '/') + "\t" + Files.size(file) + "\t"
                        + Sums.of(file).toLowerCase(Locale.ROOT));
            }
        }
        lines(folder.resolve("result.tsv"), rows);
    }

    /** With the same line ends on every system, as a run writes them. */
    private static Path lines(final Path file, final List<String> rows) throws IOException {
        return Files.writeString(file, String.join("\n", rows) + "\n");
    }

    static String quoted(final String word) {
        return '"' + word.replace("\\", "\\\\") + '"';
    }
}
