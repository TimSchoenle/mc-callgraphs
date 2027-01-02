package de.timscho.mccallgraphs.plugin;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/**
 * Gives a build the extension {@code callGraphs}, where it names the graphs it reads, and the task
 * {@code fetchCallGraphs}, which gets all of them ahead of time.
 */
public final class CallGraphsPlugin implements Plugin<Project> {

    private static final String LOCK_FILE = "call-graphs.lock.tsv";

    @Override
    public void apply(final Project project) {
        final CallGraphsExtension graphs = project.getExtensions().create("callGraphs", CallGraphsExtension.class);
        graphs.getLockFile()
                .convention(project.getRootProject()
                        .getLayout()
                        .getProjectDirectory()
                        .file(LOCK_FILE));
        graphs.getStore()
                .convention(project.getLayout()
                        .dir(project.provider(() -> project.getGradle()
                                .getGradleUserHomeDir()
                                .toPath()
                                .resolve("caches")
                                .resolve("mc-callgraphs")
                                .toFile())));
        graphs.getOffline().convention(project.getGradle().getStartParameter().isOffline());
        project.getTasks().register("fetchCallGraphs", FetchCallGraphs.class, task -> {
            task.setGroup("build setup");
            task.setDescription("Gets every call graph this project names, checks it and makes it.");
            task.getGraphs().set(graphs.getNamed());
        });
    }
}
