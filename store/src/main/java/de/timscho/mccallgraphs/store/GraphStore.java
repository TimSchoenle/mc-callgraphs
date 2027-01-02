package de.timscho.mccallgraphs.store;

import de.timscho.mccallgraphs.fetch.Checksum;
import de.timscho.mccallgraphs.fetch.Fetcher;
import de.timscho.mccallgraphs.fetch.WantedFile;
import de.timscho.mccallgraphs.packer.FrontEnd;
import de.timscho.mccallgraphs.packer.GraphCache;
import de.timscho.mccallgraphs.packer.NumbersForm;
import de.timscho.mccallgraphs.packer.PackException;
import de.timscho.mccallgraphs.packer.PinnedFiles;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The graphs on this machine. A graph that is not here yet is fetched, checked and made again; after that it needs no
 * network. A build gets exactly the graph its lock file names or none.
 *
 * <p>The folder holds {@code graphs} with the full graphs, {@code releases} with what was fetched of each release,
 * {@code files} with the jars, each below its checksum, and {@code runtimes}. Everything in it can be had again.
 */
public final class GraphStore {

    /** Where the releases lie; the name of a graph and a file follow. */
    public static final URI RELEASES = URI.create("https://github.com/TimSchoenle/mc-callgraphs/releases/download/");

    /** GitHub keeps the files of a release on hosts of their own. No other file may lead elsewhere. */
    private static final Set<String> HOSTS_OF_RELEASES =
            Set.of("release-assets.githubusercontent.com", "objects.githubusercontent.com");

    private static final String CONTENTS = "contents.tsv";
    private static final int FRONT_END_MEGABYTES = 2200;
    private static final int SHORT = 16;

    private final Path root;
    private final URI releases;
    private final Source fromReleases;
    private final Source fromElsewhere;
    private final Maker maker;

    /**
     * Opens the store.
     *
     * @param root its folder, which need not exist
     * @param isOffline whether the network must not be used
     */
    public GraphStore(final Path root, final boolean isOffline) {
        this(
                root,
                RELEASES,
                isOffline ? GraphStore::find : new Fetcher(HOSTS_OF_RELEASES)::fetch,
                isOffline ? GraphStore::find : new Fetcher(Set.of())::fetch,
                NumbersForm::rebuild);
    }

    /** For tests, which have a server of their own and no solver. */
    GraphStore(
            final Path root,
            final URI releases,
            final Source fromReleases,
            final Source fromElsewhere,
            final Maker maker) {
        this.root = root.toAbsolutePath().normalize();
        this.releases = releases;
        this.fromReleases = fromReleases;
        this.fromElsewhere = fromElsewhere;
        this.maker = maker;
    }

    /** Makes sure that a file is there and right, as {@link Fetcher#fetch} does. */
    @FunctionalInterface
    interface Source {
        boolean fetch(WantedFile wanted, Path target) throws IOException, InterruptedException;
    }

    /** Makes the full graph, as {@link NumbersForm#rebuild} does. */
    @FunctionalInterface
    interface Maker {
        Object make(Path published, PinnedFiles files, FrontEnd frontEnd, Path packed, Path work) throws PackException;
    }

    /** Takes only what is here already. */
    private static boolean find(final WantedFile wanted, final Path target) throws IOException {
        if (Files.isRegularFile(target) && Files.size(target) == wanted.size()) {
            final MessageDigest digest = sha256();
            try (InputStream in = new DigestInputStream(Files.newInputStream(target), digest)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            if (wanted.checksums().contains(Checksum.sha256(HexFormat.of().formatHex(digest.digest())))) {
                return false;
            }
        }
        throw new StoreException(
                "the build is offline, and " + target.getFileName() + " is not on this machine or is damaged");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }

    /**
     * Gives the folder of a full graph.
     *
     * @param pin what the lock file says of it
     * @return the folder, to be read only
     * @throws StoreException if exactly this graph cannot be had
     * @throws IOException if the disk fails
     * @throws InterruptedException if the thread is interrupted while it waits for the network
     */
    public Path open(final LockFile.Pin pin) throws IOException, InterruptedException {
        final URI release = this.releases.resolve(pin.graph() + "/");
        final Path folder = this.root.resolve("releases").resolve(pin.sha256());
        final Path listed = folder.resolve(ReleaseList.FILE);
        final WantedFile wantedList =
                new WantedFile(release.resolve(ReleaseList.FILE), pin.bytes(), List.of(Checksum.sha256(pin.sha256())));
        this.get(pin, this.fromReleases, wantedList, listed);
        final ReleaseList list = ReleaseList.read(Files.readString(listed), pin.graph());

        final Path published = folder.resolve("published");
        for (final ReleaseList.Entry entry : list.of(ReleaseList.Role.PUBLISHED)) {
            if (entry.name().equals(CONTENTS)) {
                this.get(pin, this.fromReleases, entry.wanted(release), published.resolve(CONTENTS));
            }
        }
        final Fault fault = new Fault();
        try {
            return new GraphCache(this.root.resolve("graphs"))
                    .graph(published, (packed, work) -> this.make(pin, release, list, packed, work, fault));
        } catch (final PackException e) {
            fault.raise();
            throw new StoreException("the graph " + pin.graph() + " could not be made: " + e.getMessage(), e);
        }
    }

    /**
     * For a graph that gave an error while it was read: reads all of it and deletes it if a file is damaged. The next
     * {@link #open} makes it anew.
     *
     * @param graph the folder {@link #open} gave
     * @return whether it was damaged
     * @throws IOException if it cannot be read or deleted
     */
    public boolean deleteIfBroken(final Path graph) throws IOException {
        try {
            return new GraphCache(this.root.resolve("graphs")).deleteIfBroken(graph);
        } catch (final PackException e) {
            throw new StoreException("a graph of the store: " + e.getMessage(), e);
        }
    }

    /** What went wrong while the files were fetched, as the cache hands on faults of its own kind only. */
    private static final class Fault {
        private @Nullable IOException disk;
        private @Nullable InterruptedException stopped;

        private void raise() throws IOException, InterruptedException {
            if (this.stopped != null) {
                throw this.stopped;
            }
            if (this.disk != null) {
                throw this.disk;
            }
        }
    }

    private void make(
            final LockFile.Pin pin,
            final URI release,
            final ReleaseList list,
            final Path packed,
            final Path work,
            final Fault fault)
            throws PackException {
        final Path published =
                this.root.resolve("releases").resolve(pin.sha256()).resolve("published");
        final PinnedFiles files;
        final List<Path> solver;
        final Path java = Path.of(System.getProperty("java.home"));
        try {
            for (final ReleaseList.Entry entry : list.of(ReleaseList.Role.PUBLISHED)) {
                this.get(pin, this.fromReleases, entry.wanted(release), published.resolve(entry.name()));
            }
            files = new PinnedFiles(
                    this.jars(pin, release, list.of(ReleaseList.Role.PROGRAM)).getFirst(),
                    this.jars(pin, release, list.of(ReleaseList.Role.LIBRARY)),
                    this.runtime(pin, release, list.of(ReleaseList.Role.RUNTIME), java));
            solver = this.jars(pin, release, list.of(ReleaseList.Role.SOLVER));
        } catch (final IOException e) {
            fault.disk = e;
            throw new PackException(PackException.Code.IO, "the files of the graph", e);
        } catch (final InterruptedException e) {
            fault.stopped = e;
            throw new PackException(PackException.Code.IO, "the files of the graph", e);
        }
        final FrontEnd frontEnd = new FrontEnd(java.resolve("bin").resolve("java"), solver, FRONT_END_MEGABYTES);
        this.maker.make(published, files, frontEnd, packed, work);
    }

    private List<Path> jars(final LockFile.Pin pin, final URI release, final List<ReleaseList.Entry> entries)
            throws IOException, InterruptedException {
        final List<Path> jars = new ArrayList<>();
        for (final ReleaseList.Entry entry : entries) {
            final WantedFile wanted = entry.wanted(release);
            final Path jar = this.root.resolve("files").resolve(entry.sha256()).resolve(entry.name());
            this.get(pin, this.sourceOf(entry), wanted, jar);
            jars.add(jar);
        }
        return jars;
    }

    private Path runtime(
            final LockFile.Pin pin, final URI release, final List<ReleaseList.Entry> entries, final Path java)
            throws IOException, InterruptedException {
        final List<String> sums = new ArrayList<>();
        final List<WantedFile> wanted = new ArrayList<>();
        for (final ReleaseList.Entry entry : entries) {
            wanted.add(entry.wanted(release));
            sums.add(entry.sha256().substring(0, SHORT));
        }
        final Path runtime = this.root.resolve("runtimes").resolve(String.join("-", sums));
        for (int i = 0; i < entries.size(); i++) {
            this.get(
                    pin,
                    this.sourceOf(entries.get(i)),
                    wanted.get(i),
                    runtime.resolve(entries.get(i).name()));
        }
        putReader(java, runtime);
        return runtime;
    }

    /**
     * Puts the program that reads the runtime's classes beside them. Its code runs in the front end, so it is no file of
     * the release but a copy of the one in the Java that runs here, and whatever else lies there is replaced.
     */
    private static void putReader(final Path java, final Path runtime) throws IOException {
        final Path reader = Path.of("lib", "jrt-fs.jar");
        final Path own = java.resolve(reader);
        final Path beside = runtime.resolve(reader);
        if (Files.isRegularFile(beside) && Files.mismatch(own, beside) < 0) {
            return;
        }
        final Path part = Files.createTempFile(runtime, "reader-", ".part");
        try {
            Files.copy(own, part, StandardCopyOption.REPLACE_EXISTING);
            Files.move(part, beside, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private Source sourceOf(final ReleaseList.Entry entry) {
        return entry.address().equals(ReleaseList.SAME_RELEASE) ? this.fromReleases : this.fromElsewhere;
    }

    private void get(final LockFile.Pin pin, final Source source, final WantedFile wanted, final Path target)
            throws IOException, InterruptedException {
        try {
            source.fetch(wanted, target);
        } catch (final IOException e) {
            throw new StoreException("the graph " + pin.graph() + " cannot be had: " + e.getMessage(), e);
        }
    }
}
