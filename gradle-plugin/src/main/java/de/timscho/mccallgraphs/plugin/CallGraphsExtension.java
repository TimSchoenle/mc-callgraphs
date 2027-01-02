package de.timscho.mccallgraphs.plugin;

import javax.inject.Inject;
import org.gradle.api.InvalidUserDataException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ProviderFactory;

/** The graphs a build reads, each named with its release. */
public class CallGraphsExtension {

    private final ObjectFactory objects;
    private final ProviderFactory providers;
    private final RegularFileProperty lockFile;
    private final DirectoryProperty store;
    private final Property<Boolean> offline;
    private final ListProperty<CallGraph> named;

    /**
     * Gradle calls it.
     *
     * @param objects makes the properties and the graphs
     * @param providers reads the lock file
     */
    @Inject
    public CallGraphsExtension(final ObjectFactory objects, final ProviderFactory providers) {
        this.objects = objects;
        this.providers = providers;
        this.lockFile = objects.fileProperty();
        this.store = objects.directoryProperty();
        this.offline = objects.property(Boolean.class);
        this.named = objects.listProperty(CallGraph.class);
    }

    /** The file that fixes the checksum of each release. */
    public RegularFileProperty getLockFile() {
        return this.lockFile;
    }

    /** Where the graphs are kept, for all builds of this user. */
    public DirectoryProperty getStore() {
        return this.store;
    }

    /** Whether the network must not be used; as Gradle was started, unless set. */
    public Property<Boolean> getOffline() {
        return this.offline;
    }

    /** The graphs that were named. */
    ListProperty<CallGraph> getNamed() {
        return this.named;
    }

    /**
     * Names the graph of a client. Nothing is fetched before a task opens it.
     *
     * @param version the version of the game, such as 26.3
     * @param release the release of the graph, such as client-26.3-1
     * @return the graph, to be handed to the tasks that read it
     */
    public CallGraph client(final String version, final String release) {
        if (!release.startsWith("client-" + version + "-")) {
            throw new InvalidUserDataException(release + " is no graph of the client " + version);
        }
        final CallGraph graph = this.objects.newInstance(CallGraph.class);
        graph.getRelease().set(release);
        graph.getLock().set(this.providers.fileContents(this.lockFile).getAsText());
        graph.getStore().set(this.store);
        graph.getOffline().set(this.offline);
        this.named.add(graph);
        return graph;
    }
}
