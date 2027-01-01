package io.github.timschoenle.mccallgraphs.build

import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name

/**
 * The files of this repository by its folders, not by Git's list. A rule in `.gitignore` that hides a source file would
 * otherwise hide it from the commit and from every check at once.
 *
 * Left out are the folders of tools, and the output folders of a Gradle project, which lie beside its build script. A folder
 * of the same name further down, such as a package, is read.
 *
 * @param known the paths Git has or would take
 */
class CommittedFileTree(private val root: Path, private val known: Set<String>) {

    private val found: List<String> = walk()

    /** The files to check: those of the folders, and what Git has in a folder left out. */
    val paths: List<String> = (found.filter { it in known } + known).distinct().sorted()

    /** One fault for each file Git ignores that is not one of the usual local files. Such a file is not read. */
    val faults: List<String> = found
        .filter { it !in known && !isLocal(it) }
        .map { "$it: ignored by Git, so it would be missing in the commit; repair .gitignore or move the file" }

    private fun walk(): List<String> {
        val files = mutableListOf<String>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult =
                if (directory != root && isLeftOut(directory)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                if (file.name != GIT) {
                    files += root.relativize(file).invariantSeparatorsPathString
                }
                return FileVisitResult.CONTINUE
            }
        })
        return files.sorted()
    }

    private fun isLeftOut(directory: Path): Boolean =
        directory.name in TOOLS || directory.name in OUTPUT && directory.resolveSibling(BUILD_SCRIPT).exists()

    private fun isLocal(path: String): Boolean =
        "src" !in path.split('/') && LOCAL.matches(path.substringAfterLast('/'))

    private companion object {
        const val GIT = ".git"
        const val BUILD_SCRIPT = "build.gradle.kts"
        val TOOLS = setOf(GIT, ".gradle", ".kotlin", ".idea", ".vscode")
        val OUTPUT = setOf("build", "out", "bin")
        val LOCAL = Regex(
            "local\\.properties|\\.env(\\..*)?|.*\\.(pem|key|p12|jks|log|iml|hprof|jfr)|(hs_err|replay)_pid.*" +
                "|\\.DS_Store|Thumbs\\.db|Desktop\\.ini",
        )
    }
}
