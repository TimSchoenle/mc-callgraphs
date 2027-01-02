package de.timscho.mccallgraphs.packer;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * Graphs that were made again once, kept on this machine for all later starts. The folder of a graph is named after the
 * checksum of its list of contents, which fixes every byte of its files: another graph or another form gets another
 * folder, and nothing in the cache ever has to be replaced because it is old.
 *
 * <p>A graph is made under a lock in a folder beside its place, every file is compared with the list of contents, and
 * the folder is moved in one step. So two builds make it once, and a build that is stopped leaves no half graph. A
 * later start looks only whether each file is there with its size, as reading all of it would cost more than it saves:
 * a file whose bytes changed on the disk without a change of its size is not noticed. {@link #isWhole} reads
 * everything.
 */
public final class GraphCache {
    /** The form in which the files lie in the cache; another one gets other folders. */
    private static final String LAYOUT = "2-";

    private static final long MILLIS_BETWEEN_TRIES = 100;

    /** One lock for each folder in this process, as the lock of a file is held by the process as a whole. */
    private static final ConcurrentHashMap<Path, ReentrantLock> HELD = new ConcurrentHashMap<>();

    private final Path root;

    /**
     * Opens a cache.
     *
     * @param root its folder, which need not exist
     */
    public GraphCache(final Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** Makes the stored graph. */
    @FunctionalInterface
    public interface Maker {
        /**
         * Makes the graph.
         *
         * @param packed the folder to write, which does not exist
         * @param work an existing empty folder for files in between
         * @throws PackException if it did not end well
         */
        void make(Path packed, Path work) throws PackException;
    }

    /**
     * Gives the folder of a stored graph, made now if it is not there or broken.
     *
     * @param published the published folder of the graph
     * @param maker makes it, mostly by {@link NumbersForm#rebuild}
     * @return the folder, to be read only
     * @throws PackException if it could not be made
     */
    public Path graph(final Path published, final Maker maker) throws PackException {
        try {
            final String key = LAYOUT + new PublishedFolder(published).checksum();
            final Path graph = this.root.resolve(key);
            if (new StoredFolder(graph).hasAllFiles()) {
                return graph;
            }
            Files.createDirectories(this.root);
            this.make(graph, key, maker);
            return graph;
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "the cache of the graphs", e);
        }
    }

    /**
     * Reads a graph of the cache to its end and compares every file with the checksum in its list.
     *
     * @param graph the folder {@link #graph} gave
     * @return whether all are the same
     * @throws PackException if it cannot be read
     */
    public static boolean isWhole(final Path graph) throws PackException {
        try {
            final StoredFolder stored = new StoredFolder(graph);
            return stored.hasAllFiles() && stored.hasAllBytes();
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "reading a graph of the cache", e);
        }
    }

    private void make(final Path graph, final String key, final Maker maker) throws IOException, PackException {
        final ReentrantLock mine = HELD.computeIfAbsent(graph, _ -> new ReentrantLock());
        mine.lock();
        try (FileChannel channel = FileChannel.open(
                        this.root.resolve(key + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = locked(channel)) {
            // another build may have made it while this one waited
            if (!lock.isValid() || new StoredFolder(graph).hasAllFiles()) {
                return;
            }
            this.deleteLeftovers(key);
            final Path work = Files.createDirectory(this.root.resolve(key + ".work"));
            if (Files.exists(graph)) {
                // in one step, so that nobody opens it while it is being deleted
                Files.move(graph, work.resolve("broken"), StandardCopyOption.ATOMIC_MOVE);
            }
            maker.make(graph, work);
            NewFolder.delete(work);
            if (!new StoredFolder(graph).hasAllFiles()) {
                throw new PackException(PackException.Code.MISSING_FILE, "the graph just made is not whole");
            }
        } finally {
            mine.unlock();
        }
    }

    /**
     * Waits for the lock. Java refuses at once if this process has it already, which another class loader of the same
     * Gradle process can be: {@link #HELD} is not shared with that one.
     */
    private static FileLock locked(final FileChannel channel) throws IOException {
        while (true) {
            try {
                return channel.lock();
            } catch (OverlappingFileLockException _) {
                try {
                    Thread.sleep(MILLIS_BETWEEN_TRIES);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("stopped while waiting for the cache", e);
                }
            }
        }
    }

    /** What a stopped or failed build left: folders beside that of the graph. The lock says that no build is at work. */
    private void deleteLeftovers(final String key) throws IOException {
        final List<Path> left;
        try (Stream<Path> all = Files.list(this.root)) {
            left = all.filter(Files::isDirectory)
                    .filter(one -> String.valueOf(one.getFileName()).startsWith(key + "."))
                    .toList();
        }
        for (final Path one : left) {
            NewFolder.delete(one);
        }
    }
}
