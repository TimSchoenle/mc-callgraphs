package de.timscho.mccallgraphs.packer;

import java.io.File;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Starts the pinned solver's front end in a process of its own. The files with the method bodies are not published: the
 * front end makes them from the jars again. Published is only the rest: the bodies that the solver made itself and that
 * stand in no pinned file.
 */
final class BodyStep {
    /** The program, which is part of the solver's module, as it works on the solver's classes. */
    static final String MAIN = "de.timscho.mccallgraphs.solve.BodyFiles";

    /** As every program of a run: the zone of the computer must not be able to change a result. */
    private static final String ZONE = "-Duser.timezone=UTC";

    private static final Path READER = Path.of("lib", "jrt-fs.jar");

    private final PinnedFiles files;
    private final FrontEnd frontEnd;
    private final Path work;

    BodyStep(final PinnedFiles files, final FrontEnd frontEnd, final Path work) {
        this.files = files;
        this.frontEnd = frontEnd;
        this.work = work;
    }

    /** Writes the rest from the files of a stored graph. */
    void writeRest(final Path stored, final Path rest) throws IOException, PackException {
        this.run("rest", stored, rest);
    }

    /** Writes the files with the bodies into a folder that has all other files of the graph. */
    void writeBodies(final Path stored, final Path rest) throws IOException, PackException {
        this.run("bodies", stored, rest);
    }

    private void run(final String step, final Path stored, final Path rest) throws IOException, PackException {
        this.requireReader();
        final List<String> rows = new ArrayList<>(List.of(
                step,
                stored.toString(),
                rest.toString(),
                this.files.program().toString(),
                this.files.runtime().toString()));
        this.files.libraries().forEach(library -> rows.add(library.toString()));
        final Path arguments =
                Files.writeString(this.work.resolve("front-end-" + step + ".arguments"), StoredFolder.rows(rows));
        // the class path stands in a file, as it may be longer than a command line may be
        final String classPath =
                this.frontEnd.classPath().stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator));
        final Path options = this.work.resolve("front-end-" + step + ".options");
        writeOptions(options, "-cp\n\"" + classPath.replace("\\", "\\\\") + "\"\n");
        final Process process = new ProcessBuilder(
                        this.frontEnd.java().toString(),
                        ZONE,
                        "-Xmx" + this.frontEnd.heapMegabytes() + "m",
                        "@" + options,
                        MAIN,
                        arguments.toString())
                .redirectErrorStream(true)
                .redirectOutput(this.work.resolve("front-end-" + step + ".log").toFile())
                .start();
        final int code = ended(process);
        if (code != 0) {
            throw new PackException(
                    PackException.Code.FRONT_END_FAILED,
                    "step " + step + " ended with the code " + code + ", its output is in the folder for the work");
        }
    }

    /**
     * The front end runs the code of the reader that lies beside the runtime's classes, so only the one of the Java it
     * runs on may lie there.
     */
    private void requireReader() throws IOException, PackException {
        final Path program = this.frontEnd.java();
        final Path java = Files.exists(program) ? program.toRealPath() : program.toAbsolutePath();
        final Path own = java.resolveSibling("..").resolve(READER).normalize();
        final Path beside = this.files.runtime().resolve(READER);
        if (!Files.isRegularFile(own) || !Files.isRegularFile(beside) || Files.mismatch(own, beside) >= 0) {
            throw new PackException(
                    PackException.Code.WRONG_PIN,
                    "lib/jrt-fs.jar of the runtime is not the one of the Java that runs the solver");
        }
    }

    /** The program java reads such a file in the encoding of the system, which on Windows is not UTF-8. */
    private static void writeOptions(final Path file, final String options) throws IOException {
        final Charset ofSystem = Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"));
        try {
            Files.writeString(file, options, ofSystem);
        } catch (final CharacterCodingException e) {
            throw new IOException(
                    "a folder of the solver has a name that this system cannot give to java; on Linux start it with a"
                            + " language that has all letters, such as LC_ALL=C.UTF-8",
                    e);
        }
    }

    private static int ended(final Process process) throws IOException {
        try {
            return process.waitFor();
        } catch (final InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("stopped while the front end was at work", e);
        }
    }
}
