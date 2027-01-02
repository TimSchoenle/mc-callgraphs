package de.timscho.mccallgraphs.finish;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What the analysis was started with, from the file with its command: one argument a row, in quotes.
 *
 * @param run the name of the run, which stands in every file it wrote
 * @param version the version of the game
 * @param program the jar that was analysed
 * @param runtime the folder of its Java runtime
 * @param libraries the jars of its libraries, in the order of the class path
 * @param solver the jars of the solver, in the order of the class path
 */
record RunCommand(String run, String version, Path program, Path runtime, List<Library> libraries, List<Path> solver) {

    private static final String MAIN = "de.timscho.mccallgraphs.solve.CallGraphRun";

    /** Where the analysed jar stands behind the main class: the word run, the graph's folder, the folder for work, the jar. */
    private static final int PROGRAM = 4;

    private static final String LIBRARY = "lib|";
    private static final Pattern RUN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VERSION = Pattern.compile("[0-9]+(\\.[0-9]+)+");

    RunCommand {
        libraries = List.copyOf(libraries);
        solver = List.copyOf(solver);
    }

    /**
     * A library.
     *
     * @param name its name in the key of the graph
     * @param jar its file
     */
    record Library(String name, Path jar) {}

    static RunCommand read(final Path file) throws IOException {
        final List<String> words = new ArrayList<>();
        for (final String row : Files.readAllLines(file)) {
            words.add(unquoted(row));
        }
        final int main = words.indexOf(MAIN);
        final int classPath = words.indexOf("-cp");
        if (main < 0 || main + PROGRAM >= words.size() || classPath < 0 || classPath > main) {
            throw new IOException("the command of the run starts no analysis");
        }
        final List<Library> libraries = new ArrayList<>();
        for (final String word : words.subList(main, words.size())) {
            if (word.startsWith(LIBRARY)) {
                final int end = word.lastIndexOf('|');
                libraries.add(new Library(word.substring(LIBRARY.length(), end), Path.of(word.substring(end + 1))));
            }
        }
        final List<Path> solver = new ArrayList<>();
        for (final String jar : words.get(classPath + 1).split(Pattern.quote(File.pathSeparator), -1)) {
            solver.add(Path.of(jar));
        }
        final List<String> options = words.subList(0, main);
        return new RunCommand(
                matching(RUN, option(options, "-Dtai.run=")),
                matching(VERSION, option(options, "-Dmccallgraphs.release=")),
                Path.of(words.get(main + PROGRAM)),
                Path.of(option(options, "-Dmccallgraphs.jdkImage=")),
                libraries,
                solver);
    }

    /** The option's value. The JVM takes the last of several, so more than one is refused. */
    private static String option(final List<String> options, final String name) throws IOException {
        final List<String> found =
                options.stream().filter(word -> word.startsWith(name)).toList();
        if (found.size() != 1) {
            throw new IOException("the command of the run has " + name + " " + found.size() + " times");
        }
        return found.getFirst().substring(name.length());
    }

    private static String matching(final Pattern pattern, final String value) throws IOException {
        if (!pattern.matcher(value).matches()) {
            throw new IOException("the command of the run has a name of another form: " + value);
        }
        return value;
    }

    /** An argument as a virtual machine reads it from a file. */
    private static String unquoted(final String row) throws IOException {
        if (row.length() < 2 || !row.startsWith("\"") || !row.endsWith("\"")) {
            throw new IOException("the command of the run has a row without quotes");
        }
        final StringBuilder word = new StringBuilder();
        boolean isBehindSlash = false;
        for (final char one : row.substring(1, row.length() - 1).toCharArray()) {
            isBehindSlash = one == '\\' && !isBehindSlash;
            if (!isBehindSlash) {
                word.append(one);
            }
        }
        return word.toString();
    }
}
