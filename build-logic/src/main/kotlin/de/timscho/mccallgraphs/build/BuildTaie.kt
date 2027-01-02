package de.timscho.mccallgraphs.build

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * Builds our fork of Tai-e from one commit, with the fork's own build, and puts it into a Maven folder from which the
 * module `solve` takes it. So nothing prebuilt is used: what runs is what the commit says.
 */
abstract class BuildTaie : DefaultTask() {
    /** Where the fork is fetched from. */
    @get:Input
    abstract val repository: Property<String>

    /** The whole id of the commit; a branch or a tag could change. */
    @get:Input
    abstract val commit: Property<String>

    /** The Maven folder that holds the result. */
    @get:OutputDirectory
    abstract val target: DirectoryProperty

    /** The folder of the fork's sources. */
    @get:Internal
    abstract val sources: DirectoryProperty

    /** The folder of the Java 17 that compiles the fork; without it Gradle looks for one. */
    @get:Internal
    abstract val java: Property<String>

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val id = commit.get()
        if (!id.matches(Regex("[0-9a-f]{40}"))) {
            throw GradleException("the pin of Tai-e is no whole commit id: $id")
        }
        val folder = sources.get().asFile
        folder.deleteRecursively()
        folder.mkdirs()
        target.get().asFile.deleteRecursively()
        run(folder, "git", "init", "--quiet")
        // The same bytes on every system: no line end is changed at the checkout, and some texts go into the jar.
        run(folder, "git", "config", "core.autocrlf", "false")
        run(folder, "git", "config", "core.eol", "lf")
        run(folder, "git", "fetch", "--quiet", "--depth", "1", repository.get(), id)
        run(folder, "git", "-c", "advice.detachedHead=false", "checkout", "--quiet", "FETCH_HEAD")
        val head = ByteArrayOutputStream()
        exec.exec {
            workingDir = folder
            commandLine("git", "rev-parse", "HEAD")
            standardOutput = head
        }
        if (head.toString(Charsets.UTF_8).trim() != id) {
            throw GradleException("fetched $head instead of $id")
        }
        val order = File(temporaryDir, "order.init.gradle")
        order.writeText(SORTED_SOURCES)
        val windows = System.getProperty("os.name").startsWith("Windows")
        run(
            folder,
            if (windows) File(folder, "gradlew.bat").path else File(folder, "gradlew").path,
            "--init-script", order.path, "--no-daemon", "--no-configuration-cache", "--console=plain", "-Duser.timezone=UTC", "publishToMavenLocal", "-x", "test", "-x", "javadoc",
            "-Dmaven.repo.local=${target.get().asFile}",
            "-PprojectGroupId=com.github.TimSchoenle", "-PprojectArtifactId=Tai-e", "-PprojectVersion=$id",
            *onlyJava(),
        )
    }

    /** With a named Java the fork's build may take no other one, neither from the machine nor from the network. */
    private fun onlyJava(): Array<String> {
        val home = java.orNull ?: return emptyArray()
        if (!File(home, "release").isFile) {
            throw GradleException("TAIE_JAVA names no Java: $home")
        }
        logger.lifecycle("the fork is compiled with " + File(home, "release").readLines().first { it.startsWith("JAVA_RUNTIME_VERSION=") })
        return arrayOf(
            "-Porg.gradle.java.installations.paths=$home",
            "-Porg.gradle.java.installations.auto-detect=false",
            "-Porg.gradle.java.installations.auto-download=false",
        )
    }

    private fun run(folder: File, vararg command: String) {
        exec.exec {
            workingDir = folder
            commandLine(*command)
        }
    }

    private companion object {
        /**
         * Gives the compiler the source files sorted by name. Gradle hands them on as the file system lists them, and that order differs from machine to machine. It reaches the class files:
         * for a sealed type without `permits`, the compiler lists the subtypes in the order it meets them.
         */
        val SORTED_SOURCES =
            """
            allprojects { project ->
                afterEvaluate {
                    tasks.withType(JavaCompile).configureEach { task ->
                        def root = project.projectDir.toPath()
                        task.source = task.source.files.sort { root.relativize(it.toPath()).toString().replace('\\', '/') }
                    }
                }
            }
            """.trimIndent()
    }
}
