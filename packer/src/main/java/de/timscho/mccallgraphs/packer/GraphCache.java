package de.timscho.mccallgraphs.packer;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Graphs that were made again once, kept on this machine for all later starts. The folder of a graph is named after the
 * checksum of its list of contents, which fixes every byte of its files: another graph or another form gets another
 * folder, and nothing in the cache ever has to be replaced because it is old.
 *
 * <p>A graph is made under a lock in a folder beside its place, every file is compared with the list of contents, and
 * the folder is moved in one step. So two builds make it once, and a build that is stopped leaves no half graph. A
 * later start looks only whether each file is there with its size, as reading all of it would cost more than it saves:
 * a file whose bytes changed on the disk without a change of its size is not noticed then. {@link #isWhole} reads
 * everything, and {@link #deleteIfBroken} is for whoever met such a file while reading.
 *
 * <p>Graphs in a form older than this one are deleted a month after their last use, when a graph is made.
 */
public final class GraphCache {
    /** The form in which the files lie in the cache; another one gets other folders. */
    private static final int LAYOUT = 2;

    private static final Pattern GRAPH = Pattern.compile("([0-9]{1,4})-[0-9a-f]{64}");
    private static final String LOCK = ".lock";
    private static final Duration KEPT = Duration.ofDays(30);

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
            final String key = LAYOUT + "-" + new PublishedFolder(published).checksum();
            final Path graph = this.root.resolve(key);
            if (new StoredFolder(graph).hasAllFiles()) {
                this.markUsed(key);
                return graph;
            }
            Files.createDirectories(this.root);
            this.make(graph, key, maker);
            this.deleteOldForms();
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

    /**
     * For a graph that gave an error while it was read: compares every file with its checksum and deletes the graph if
     * one differs. The next call of {@link #graph} makes it anew. A graph that is whole stays, as the error has another
     * cause then.
     *
     * @param graph the folder {@link #graph} gave
     * @return whether it was broken
     * @throws PackException if it cannot be read or deleted
     */
    public boolean deleteIfBroken(final Path graph) throws PackException {
        final Path place = graph.toAbsolutePath().normalize();
        final String key = String.valueOf(place.getFileName());
        if (!this.root.equals(place.getParent()) || !GRAPH.matcher(key).matches()) {
            throw new IllegalArgumentException("no graph of this cache");
        }
        try {
            return this.underLock(key, () -> {
                if (!Files.exists(place) || isWhole(place)) {
                    return false;
                }
                this.delete(key);
                return true;
            });
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "deleting a broken graph of the cache", e);
        }
    }

    private void make(final Path graph, final String key, final Maker maker) throws IOException, PackException {
        this.underLock(key, () -> {
            // another build may have made it while this one waited
            if (new StoredFolder(graph).hasAllFiles()) {
                return false;
            }
            this.delete(key);
            final Path work = Files.createDirectory(this.root.resolve(key + ".work"));
            maker.make(graph, work);
            NewFolder.delete(work);
            if (!new StoredFolder(graph).hasAllFiles()) {
                throw new PackException(PackException.Code.MISSING_FILE, "the graph just made is not whole");
            }
            return true;
        });
    }

    /** What is done while no other build works on the same graph. */
    @FunctionalInterface
    private interface Step {
        boolean run() throws IOException, PackException;
    }

    private boolean underLock(final String key, final Step step) throws IOException, PackException {
        final ReentrantLock mine = HELD.computeIfAbsent(this.root.resolve(key), _ -> new ReentrantLock());
        mine.lock();
        try (FileChannel channel = FileChannel.open(
                        this.root.resolve(key + LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = locked(channel)) {
            if (!lock.isValid()) {
                throw new IOException("the lock of the cache is gone");
            }
            return step.run();
        } finally {
            mine.unlock();
        }
    }

    /** The time of the lock's file says when the graph was asked for last. A cache that may only be read has none. */
    private void markUsed(final String key) throws IOException {
        final Path lock = this.root.resolve(key + LOCK);
        if (Files.isWritable(lock)) {
            Files.setLastModifiedTime(lock, FileTime.from(Instant.now()));
        }
    }

    private void deleteOldForms() throws IOException, PackException {
        final List<String> names;
        try (Stream<Path> all = Files.list(this.root)) {
            names = all.filter(Files::isDirectory)
                    .map(one -> String.valueOf(one.getFileName()))
                    .toList();
        }
        final Instant oldest = Instant.now().minus(KEPT);
        for (final String key : names) {
            final Matcher graph = GRAPH.matcher(key);
            if (graph.matches() && Integer.parseInt(graph.group(1)) < LAYOUT) {
                final Path lock = this.root.resolve(key + LOCK);
                final Path used = Files.exists(lock) ? lock : this.root.resolve(key);
                if (Files.getLastModifiedTime(used).toInstant().isBefore(oldest)) {
                    this.underLock(key, () -> {
                        this.delete(key);
                        return true;
                    });
                }
            }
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

    /**
     * Deletes a graph, if it is there, and what a stopped or failed build left: folders beside that of the graph. The
     * lock says that no build is at work.
     */
    private void delete(final String key) throws IOException {
        final Path graph = this.root.resolve(key);
        if (Files.exists(graph)) {
            // in one step, so that nobody opens it while it is being deleted
            Files.move(
                    graph,
                    Files.createTempDirectory(this.root, key + ".old-").resolve("graph"),
                    StandardCopyOption.ATOMIC_MOVE);
        }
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
