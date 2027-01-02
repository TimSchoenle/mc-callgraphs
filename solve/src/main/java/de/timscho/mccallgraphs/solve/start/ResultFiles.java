package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** The list of a finished run's result: every file with its size and checksum, so that a later change is seen. */
final class ResultFiles {

    private static final List<String> FOLDERS = List.of("graph", "merged", "raw2");
    private static final int COLUMNS = 3;

    private ResultFiles() {}

    /**
     * Writes the list.
     *
     * @throws RefusedException if the run left one of its folders empty
     */
    static void write(final RunFolder folder) throws IOException, RefusedException {
        final List<String> lines = new ArrayList<>(List.of("# file\tbytes\tSHA-256"));
        for (final Path file : all(folder)) {
            lines.add(name(folder, file) + "\t" + Files.size(file) + "\t" + Digests.of(file));
        }
        Table.write(folder.result(), lines);
    }

    /**
     * The files of the result.
     *
     * @throws RefusedException if the run left one of its folders empty
     */
    static List<Path> all(final RunFolder folder) throws IOException, RefusedException {
        final List<Path> all = new ArrayList<>();
        for (final String name : FOLDERS) {
            final List<Path> files = files(folder, folder.root().resolve(name));
            if (files.isEmpty()) {
                throw new RefusedException(Fault.Kind.RESULT, "the run wrote nothing into " + name);
            }
            all.addAll(files);
        }
        return List.copyOf(all);
    }

    /** The files that are missing, changed or not in the list. */
    static List<String> faults(final RunFolder folder) throws IOException, RefusedException {
        final List<String> faults = new ArrayList<>();
        final List<String> listed = new ArrayList<>();
        for (final List<String> row : Table.read(folder.result(), COLUMNS)) {
            final Path file = folder.root().resolve(row.getFirst());
            listed.add(row.getFirst());
            if (!Files.isRegularFile(file)
                    || !Long.toString(Files.size(file)).equals(row.get(1))
                    || !Digests.of(file).equals(row.get(2))) {
                faults.add(row.getFirst());
            }
        }
        for (final String name : FOLDERS) {
            for (final Path file : files(folder, folder.root().resolve(name))) {
                if (!listed.contains(name(folder, file))) {
                    faults.add(name(folder, file));
                }
            }
        }
        return List.copyOf(faults);
    }

    /** The name of a file below the folder of the run. */
    static String name(final RunFolder folder, final Path file) {
        return folder.root().relativize(file).toString().replace('\\', '/');
    }

    /** In the order of their names, as the order of paths is another one on each system. */
    private static List<Path> files(final RunFolder run, final Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(folder)) {
            return walk.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(file -> name(run, file)))
                    .toList();
        }
    }
}
