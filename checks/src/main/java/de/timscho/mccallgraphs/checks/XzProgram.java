package de.timscho.mccallgraphs.checks;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Where the program xz lies. Windows looks for a program in the current folder before it looks at the search path, so a
 * file with this name in a folder somebody downloaded would run. Hence it is started by its full path, and only full
 * paths of the search path count.
 */
public final class XzProgram {

    private XzProgram() {}

    /**
     * The full path of the program.
     *
     * @return the path
     * @throws IOException if no folder of the search path has it
     */
    public static Path find() throws IOException {
        final String folders = System.getenv("PATH");
        return find(folders == null ? "" : folders, File.separatorChar == '\\' ? "xz.exe" : "xz");
    }

    static Path find(final String folders, final String name) throws IOException {
        for (final String folder : folders.split(File.pathSeparator, -1)) {
            final Path program = in(folder.replace("\"", ""), name);
            if (program.isAbsolute() && Files.isRegularFile(program) && Files.isExecutable(program)) {
                return program;
            }
        }
        throw new IOException("no folder of the search path has the program xz");
    }

    /** The place in this folder; a relative one if the entry is no path at all. */
    private static Path in(final String folder, final String name) {
        try {
            return Path.of(folder, name);
        } catch (InvalidPathException _) {
            return Path.of(name);
        }
    }
}
