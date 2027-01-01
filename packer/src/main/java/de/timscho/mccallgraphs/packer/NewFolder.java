package de.timscho.mccallgraphs.packer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * A folder that is written beside its place and moved there in one step once it is whole. Closing it before that
 * deletes what was written.
 */
final class NewFolder implements AutoCloseable {
    private final Path target;
    private final Path beside;

    private NewFolder(final Path target, final Path beside) {
        this.target = target;
        this.beside = beside;
    }

    static NewFolder of(final Path target) throws IOException, PackException {
        final Path parent = target.toAbsolutePath().getParent();
        if (parent == null || Files.exists(target)) {
            throw new PackException(PackException.Code.TARGET_EXISTS, "the folder to write to exists already");
        }
        Files.createDirectories(parent);
        return new NewFolder(target, Files.createTempDirectory(parent, target.getFileName() + ".unfinished-"));
    }

    /** Where to write. */
    Path path() {
        return this.beside;
    }

    /** Moves the folder to its place. */
    void finish() throws IOException {
        Files.move(this.beside, this.target, StandardCopyOption.ATOMIC_MOVE);
    }

    @Override
    public void close() throws IOException {
        delete(this.beside);
    }

    /** Deletes a folder with all that is in it, if it is there. */
    static void delete(final Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return;
        }
        final List<Path> all;
        try (Stream<Path> walk = Files.walk(folder)) {
            all = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (final Path one : all) {
            Files.delete(one);
        }
    }
}
