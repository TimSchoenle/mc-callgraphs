package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/**
 * The one Java the solver may run on, as {@code solver-java.tsv} names it for each system. Another one could order or
 * number something differently, and a graph could not be made again.
 *
 * @param vendor who built it
 * @param version its exact version
 * @param address the archive it comes in
 * @param size the size of the archive
 * @param sha256 the checksum of the archive
 * @param modules the checksum of its file {@code lib/modules}
 */
record SolverRuntime(String vendor, String version, String address, String size, String sha256, String modules) {

    private static final String READER = "jrt-fs.jar";

    private static final int COLUMNS = 7;

    /**
     * The row of this system, compared with the Java that runs.
     *
     * @throws RefusedException if the Java that runs is another one
     */
    static SolverRuntime require(final Path table) throws IOException, RefusedException {
        final String system = system();
        for (final List<String> row : Table.read(table, COLUMNS)) {
            if (!row.getFirst().equals(system)) {
                continue;
            }
            final SolverRuntime wanted =
                    new SolverRuntime(row.get(1), row.get(2), row.get(3), row.get(4), row.get(5), row.get(6));
            final String vendor = System.getProperty("java.vendor");
            final String version = System.getProperty("java.runtime.version");
            final String modules = Digests.of(Path.of(System.getProperty("java.home"), "lib", "modules"));
            if (!wanted.vendor().equals(vendor)
                    || !wanted.version().equals(version)
                    || !wanted.modules().equals(modules)) {
                throw new RefusedException(
                        Fault.Kind.SOLVER,
                        "the solver runs on " + vendor + " " + version + " with modules " + modules + ", it must be "
                                + wanted.vendor() + " " + wanted.version() + " with " + wanted.modules());
            }
            return wanted;
        }
        throw new RefusedException(Fault.Kind.SOLVER, "no Java is named for the system " + system);
    }

    /**
     * Puts the reader of the runtime's classes beside them: a copy of the one in the Java that runs the solver, as its
     * code runs there. The solver refuses any other, also the one that belongs to the runtime.
     *
     * @param runtime the folder of the Java runtime the program is analysed with
     */
    static void putReader(final Path runtime) throws IOException {
        Files.copy(reader(), runtime.resolve("lib").resolve(READER), StandardCopyOption.REPLACE_EXISTING);
    }

    /** The reader in the Java that runs this program. */
    static Path reader() {
        return Path.of(System.getProperty("java.home"), "lib", READER);
    }

    private static String system() {
        final String name = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        return (name.startsWith("windows") ? "windows" : name) + "-" + System.getProperty("os.arch");
    }
}
