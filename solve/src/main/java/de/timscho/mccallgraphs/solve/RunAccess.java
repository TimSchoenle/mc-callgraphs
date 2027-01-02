package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;

/** What the start of a full run must know of the run itself: its main class, its properties and how it reads a jar. */
public final class RunAccess {

    /** The Java release whose view of a jar with classes for several releases is read. */
    public static final int JAVA = 25;

    /** The class that runs the analysis. */
    public static final String MAIN = CallGraphRun.class.getName();

    private static final int REPORT_SECONDS = 60;
    private static final int WIDE_CALL = 845;

    /** The start of a line of the log about a method whose offsets the run read itself. */
    public static final String OFFSETS_SETTLED = UnsafeOffsetUses.SETTLED;

    /** Its end if the bytecode does not tell the field. */
    public static final String EVERY_FIELD = UnsafeOffsetUses.EVERY_FIELD;

    private RunAccess() {}

    /**
     * The properties of the process that runs the analysis.
     *
     * @param version the version of the game
     * @param runtime the folder of the Java runtime the game uses
     * @param libraryData the library notes of this run
     * @param out the folder of this run's results
     * @return the arguments of the virtual machine
     */
    public static List<String> properties(
            final String version, final Path runtime, final Path libraryData, final Path out) {
        return List.of(
                property(ContextGrowthPlugin.INTERVAL, Integer.toString(REPORT_SECONDS)),
                property(ContextGrowthPlugin.THRESHOLD, "0"),
                property(WideReflectiveCalls.BOUND, Integer.toString(WIDE_CALL)),
                property(AnalysedJdk.HOME, runtime.toString()),
                property(SolveTables.FOLDER, out.resolve("diagnosis").toString()),
                property(RawFacts2.DIRECTORY, out.resolve("raw2").toString()),
                property(RawMergedArrays.DIRECTORY, out.resolve("merged").toString()),
                property(CallGraphRun.LIBRARY_DATA, libraryData.toString()),
                property(CallGraphRun.RELEASE, version),
                property(UnifiedSummaries.PROPERTY, "on"));
    }

    /**
     * The property that binds the raw facts to this run.
     *
     * @param id 64 hexadecimal digits
     * @return the argument of the virtual machine
     */
    public static String runId(final String id) {
        return property(RawFacts2.RUN, id);
    }

    /**
     * Writes the calls that the fold of the client took out of the graph, beside the raw facts of a finished run.
     *
     * @param out the folder of the run's results
     * @param program the program as it was given to the run
     * @param isFolded whether the run folds the client; if not, the list is empty
     * @return how many there are
     * @throws IOException if the folded copy is missing although the run folds, or a file cannot be read or written
     */
    public static int writeFoldedCalls(final Path out, final Path program, final boolean isFolded) throws IOException {
        final SortedSet<String> rows = isFolded
                ? FoldedCalls.between(program, out.resolve("work").resolve(ClientSideFold.JAR))
                : Collections.emptySortedSet();
        FoldedCalls.write(out.resolve("raw2"), rows);
        return rows.size();
    }

    /**
     * A jar as the analysis reads it.
     *
     * @param jar the jar
     * @param folder where a copy goes if the jar has classes for several Java releases
     * @return the jar itself or the copy
     * @throws IOException if the jar cannot be read or the copy cannot be written
     */
    public static Path view(final Path jar, final Path folder) throws IOException {
        return MultiReleaseJars.view(jar, JAVA, folder);
    }

    /**
     * The methods whose callbacks the analysis has in its table, for any version of their library. A library that has such a
     * method and no row of its own ends the analysis, so no version is needed here.
     *
     * @return each method by its class, name and descriptor
     */
    public static Set<String> registeringMethods() {
        return UpcallPlugin.registers();
    }

    private static String property(final String name, final String value) {
        return "-D" + name + "=" + value;
    }
}
