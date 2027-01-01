package io.github.timschoenle.mccallgraphs.build

import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Writes the Checkstyle configuration of a module: the shared ruleset's configuration, read from its jar, with this
 * build's own filters inserted as the first children of its `TreeWalker` module.
 *
 * The ruleset ships inside a dependency, so this build cannot edit it; the ruleset documents a filter in the
 * consumer's own configuration as the way to add local suppressions. The filters are an input of this task, so a
 * change to them or to the ruleset reruns every Checkstyle task.
 */
@CacheableTask
abstract class ComposeCheckstyleConfig : DefaultTask() {

    /** The ruleset jar or jars; exactly one of them holds [entry]. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val ruleset: ConfigurableFileCollection

    /** The path of the configuration inside the ruleset jar. */
    @get:Input
    abstract val entry: Property<String>

    /** The XML of this build's `TreeWalker` filters, inserted unchanged. */
    @get:Input
    abstract val filters: Property<String>

    /** The composed configuration. */
    @get:OutputFile
    abstract val destination: RegularFileProperty

    /** Reads the ruleset's configuration, inserts the filters and writes the result. */
    @TaskAction
    fun compose() {
        val composed = insertFilters(readEntry(entry.get()), filters.get())
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        file.writeText(composed, Charsets.UTF_8)
    }

    private fun readEntry(path: String): String {
        var found: String? = null
        for (jar in ruleset.files) {
            ZipFile(jar).use { zip ->
                val zipEntry = zip.getEntry(path) ?: return@use
                if (found != null) {
                    throw GradleException("more than one ruleset jar holds $path")
                }
                found = zip.getInputStream(zipEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            }
        }
        return found ?: throw GradleException("no ruleset jar holds $path: ${ruleset.files}")
    }

    companion object {
        /** The opening tag the filters follow. */
        private const val TREE_WALKER = "<module name=\"TreeWalker\">"

        /** The resource of the build logic that holds this build's `TreeWalker` filters. */
        private const val FILTERS = "checkstyle-tree-walker-filters.xml"

        /**
         * Returns [rules] with [filters] inserted on a new line right after the opening tag of its `TreeWalker` module.
         *
         * @throws GradleException unless [rules] holds exactly one `TreeWalker` module
         */
        fun insertFilters(rules: String, filters: String): String {
            val start = rules.indexOf(TREE_WALKER)
            if (start < 0 || start != rules.lastIndexOf(TREE_WALKER)) {
                throw GradleException("the ruleset configuration must hold exactly one $TREE_WALKER")
            }
            val insertAt = start + TREE_WALKER.length
            val trimmed = filters.trimEnd()
            return buildString(rules.length + trimmed.length + 1) {
                append(rules, 0, insertAt)
                append('\n')
                append(trimmed)
                append(rules, insertAt, rules.length)
            }
        }

        /** This build's `TreeWalker` filters, read from the build logic's resources. */
        fun projectFilters(): String {
            val stream = ComposeCheckstyleConfig::class.java.getResourceAsStream(FILTERS)
                ?: throw GradleException("the build logic misses its resource $FILTERS")
            return stream.use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }
}
