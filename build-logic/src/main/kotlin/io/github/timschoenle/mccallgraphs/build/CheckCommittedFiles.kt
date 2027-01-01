package io.github.timschoenle.mccallgraphs.build

import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

/**
 * Checks every file and commit message against [CommittedFileRules]. The files are those of the folders
 * ([CommittedFileTree]); a source file Git ignores is a fault of its own. The task has no inputs of its own and always runs.
 */
@DisableCachingByDefault(because = "It reads the whole repository")
abstract class CheckCommittedFiles @Inject constructor(private val processes: ExecOperations) : DefaultTask() {

    /** The top directory of the repository. */
    @get:Internal
    abstract val root: DirectoryProperty

    /** The path of the list of [PrivateWords], which lies outside the repository. Without it they are not checked. */
    @get:Internal
    abstract val privateWords: Property<String>

    /** Whether this is the check before something leaves this computer: the list is needed, and unpushed history is read. */
    @get:Internal
    abstract val beforePublishing: Property<Boolean>

    /** Reads the files and fails with every fault. */
    @TaskAction
    fun check() {
        val rules = CommittedFileRules(readPrivateWords())
        val known = git("ls-files", "-z", "--cached", "--others", "--exclude-standard").split(ZERO).filter { it.isNotEmpty() }
        if (known.isEmpty()) {
            throw GradleException("Git names no file of this repository")
        }
        val tree = CommittedFileTree(root.get().asFile.toPath(), known.toSet())
        val faults = tree.faults + faultsOfMessages(rules) + tree.paths.flatMap { path ->
            val file = root.get().file(path).asFile
            if (file.isFile) faultsOf(rules, path, file.readBytes()) else emptyList()
        } + if (beforePublishing.get()) faultsOfHistory(rules) else emptyList()
        if (faults.isNotEmpty()) {
            throw GradleException("These files must not be committed as they are:\n" + faults.joinToString("\n"))
        }
        logger.lifecycle("{} files checked, no fault", tree.paths.size)
    }

    private fun readPrivateWords(): PrivateWords {
        if (!privateWords.isPresent) {
            if (beforePublishing.get()) {
                throw GradleException("The list of private words is needed here: name its file with -PprivateWords=<file>")
            }
            logger.warn("private words not checked")
            return PrivateWords.NONE
        }
        val file = File(privateWords.get())
        if (!file.isFile) {
            throw GradleException("The file named as the list of private words does not exist")
        }
        if (file.canonicalFile.startsWith(root.get().asFile.canonicalFile)) {
            throw GradleException("The list of private words must not lie in the repository")
        }
        return PrivateWords.of(file.readLines())
    }

    private fun faultsOf(rules: CommittedFileRules, path: String, content: ByteArray): List<String> =
        if (content.contains(0)) {
            listOfNotNull(rules.faultOfBinary(path, content))
        } else {
            rules.faultsOfText(path, content.toString(Charsets.UTF_8))
        }

    /** The faults of the messages of all commits that are here; a shallow clone has only the last one. */
    private fun faultsOfMessages(rules: CommittedFileRules): List<String> =
        git("log", "-z", "--all", "--format=%h%n%B").split(ZERO).filter { it.isNotBlank() }.flatMap { commit ->
            rules.faultsOfMessage(commit.substringBefore('\n'), commit.substringAfter('\n'))
        }

    /** The faults of every state of a file in the commits no remote has yet: a file taken out later still goes along. */
    private fun faultsOfHistory(rules: CommittedFileRules): List<String> =
        git("-c", "core.quotePath=false", "rev-list", "--objects", "--all", "--not", "--remotes").lines()
            .filter { ' ' in it && it.substringAfter(' ').isNotEmpty() }
            .map { it.substringBefore(' ') to it.substringAfter(' ') }
            .filter { (id, _) -> git("cat-file", "-t", id).trim() == "blob" }
            .flatMap { (id, path) ->
                faultsOf(rules, path, run("cat-file", "blob", id)).map { "$it (in the history, object ${id.take(SHORT)})" }
            }

    private fun git(vararg arguments: String): String = run(*arguments).toString(Charsets.UTF_8)

    private fun run(vararg arguments: String): ByteArray {
        val output = ByteArrayOutputStream()
        processes.exec {
            workingDir = root.get().asFile
            commandLine(listOf("git") + arguments)
            standardOutput = output
        }
        return output.toByteArray()
    }

    private companion object {
        const val ZERO = '\u0000'
        const val SHORT = 10
    }
}
