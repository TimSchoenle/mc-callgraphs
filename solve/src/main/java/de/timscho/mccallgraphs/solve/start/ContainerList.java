package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A list of containers as one side of the game can use it. The lists are written for the client; a server's run leaves
 * out the lines about classes that only the client has.
 *
 * @param kept the lines that stay
 * @param left the number of lines left out
 */
record ContainerList(List<String> kept, int left) {

    /** Classes of Mojang, in the game's jars or in libraries; other names in a line belong to other libraries or to Java. */
    private static final Pattern MOJANGS = Pattern.compile("(?:net/minecraft|com/mojang)/[\\w$/]+");

    /** Packages that no library has: a class of these must be in the game. */
    private static final Pattern GAMES = Pattern.compile("(?:net/minecraft|com/mojang/blaze3d)/.*");

    /**
     * Takes what this side can use.
     *
     * @param file the name of the list, for the faults
     * @param list the list with names
     * @param program the classes of the program that is analysed
     * @param client the classes of the client
     * @throws RefusedException if a line names a class of the game that neither has
     */
    static ContainerList of(final String file, final String list, final Set<String> program, final Set<String> client)
            throws RefusedException {
        final List<String> kept = new ArrayList<>();
        final List<String> faults = new ArrayList<>();
        int left = 0;
        for (final String line :
                list.lines().filter(line -> !line.startsWith("#")).toList()) {
            boolean stays = true;
            final Matcher matcher = MOJANGS.matcher(line);
            while (matcher.find()) {
                final String name = matcher.group();
                if (program.contains(name)) {
                    continue;
                }
                if (client.contains(name)) {
                    stays = false;
                } else if (GAMES.matcher(name).matches()) {
                    faults.add(file + ": no class " + name + " in the game: " + line);
                }
            }
            if (stays) {
                kept.add(line);
            } else {
                left++;
            }
        }
        if (!faults.isEmpty()) {
            throw new RefusedException(Fault.Kind.LIST_CLASS, faults);
        }
        if (kept.isEmpty()) {
            throw new RefusedException(Fault.Kind.LIST_EMPTY, file + ": no line is left");
        }
        return new ContainerList(List.copyOf(kept), left);
    }

    /**
     * Writes the list under the checksum of its content, as the settings name it.
     *
     * @return the name of the file
     */
    String write(final Path folder) throws IOException {
        final String text = String.join("\n", this.kept) + "\n";
        final String name = Digests.of(text) + ".txt";
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(name), text);
        return name;
    }
}
