package de.timscho.mccallgraphs.plugin;

import org.gradle.api.DefaultTask;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** Gets every graph a project names, so that later builds need no network. */
@DisableCachingByDefault(because = "the graphs are kept in a store of their own")
public abstract class FetchCallGraphs extends DefaultTask {

    /** The graphs. */
    @Nested
    public abstract ListProperty<CallGraph> getGraphs();

    /** Opens each graph, which fetches and makes it if it is not here. */
    @TaskAction
    public void fetch() {
        for (final CallGraph graph : this.getGraphs().get()) {
            this.getLogger().lifecycle("{}: {}", graph.getRelease().get(), graph.folder());
        }
    }
}
