package de.timscho.mccallgraphs.solve.start;

import java.nio.file.Path;

/**
 * A library on the class path of the game.
 *
 * @param coordinate its Maven coordinate
 * @param jar the jar
 */
record Library(String coordinate, Path jar) {

    /** The file name of the jar, under which its notes stand. */
    String file() {
        return String.valueOf(this.jar.getFileName());
    }
}
