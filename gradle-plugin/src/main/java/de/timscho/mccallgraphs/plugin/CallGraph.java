package de.timscho.mccallgraphs.plugin;

import de.timscho.mccallgraphs.store.GraphName;
import de.timscho.mccallgraphs.store.GraphStore;
import de.timscho.mccallgraphs.store.LockFile;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.gradle.api.InvalidUserDataException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;

/**
 * One graph. A task takes it as a {@code @Nested} property and asks for the {@linkplain #folder folder} while it runs.
 * Its row of the lock file is the task's input: it fixes every byte of the graph, so a task runs again if, and only if,
 * it would read another one, and an up-to-date build opens none.
 */
public abstract class CallGraph {

    /** The name of the release. */
    @Internal
    public abstract Property<String> getRelease();

    @Internal
    abstract Property<String> getLock();

    @Internal
    abstract DirectoryProperty getStore();

    @Internal
    abstract Property<Boolean> getOffline();

    /**
     * What the lock file says of this graph.
     *
     * @return its row
     */
    @Input
    public String getPin() {
        return this.pin().toString();
    }

    private LockFile.Pin pin() {
        if (!this.getLock().isPresent()) {
            throw new InvalidUserDataException("there is no lock file, so nothing says which "
                    + this.getRelease().get() + " is the right one. The notes of its release show the row for it.");
        }
        try {
            return LockFile.read(this.getLock().get())
                    .pin(GraphName.of(this.getRelease().get()));
        } catch (final IOException e) {
            throw new InvalidUserDataException(String.valueOf(e.getMessage()), e);
        }
    }

    /**
     * The folder of the full graph. The first call on a machine fetches the files, checks them and makes the graph,
     * which takes minutes; later ones need no network.
     *
     * @return the folder, to be read only
     */
    public File folder() {
        try {
            return this.store().open(this.pin()).toFile();
        } catch (final IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("stopped while the graph was fetched", e);
        }
    }

    /**
     * For a task that met an error while it read the graph: compares all of it with its checksums and deletes it if a
     * file is damaged, so that the next {@link #folder} makes it anew.
     *
     * @return whether it was damaged
     */
    public boolean deleteIfBroken() {
        try {
            return this.store().deleteIfBroken(this.folder().toPath());
        } catch (final IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
    }

    private GraphStore store() {
        return new GraphStore(
                this.getStore().get().getAsFile().toPath(), this.getOffline().get());
    }
}
