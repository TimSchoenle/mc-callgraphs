package de.timscho.mccallgraphs.packer;

import java.nio.file.Path;
import java.util.List;

/**
 * The pinned solver, of which only the part is used that turns class files into the statements of method bodies. It runs
 * in a process of its own.
 *
 * @param java the java program to start it with
 * @param classPath its jars, in order
 * @param heapMegabytes the largest heap it may use
 */
public record FrontEnd(Path java, List<Path> classPath, int heapMegabytes) {

    /** Copies the list. */
    public FrontEnd {
        classPath = List.copyOf(classPath);
    }
}
