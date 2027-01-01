package io.github.timschoenle.mccallgraphs.build

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CommittedFileTreeTest {

    @TempDir
    lateinit var root: Path

    private fun files(vararg paths: String) = paths.forEach { path ->
        root.resolve(path).also { it.parent.createDirectories() }.createFile()
    }

    @Test
    fun aSourceFileGitIgnoresIsAFaultEvenInAPackageNamedLikeAnOutputFolder() {
        files("logic/build.gradle.kts", "logic/src/main/kotlin/a/build/Rules.kt", "logic/src/main/resources/a.log")

        val tree = CommittedFileTree(root, setOf("logic/build.gradle.kts"))

        assertThat(tree.faults).hasSize(2)
        assertThat(tree.faults[0]).startsWith("logic/src/main/kotlin/a/build/Rules.kt: ignored by Git")
        assertThat(tree.faults[1]).startsWith("logic/src/main/resources/a.log: ignored by Git")
        assertThat(tree.paths).containsExactly("logic/build.gradle.kts")
    }

    @Test
    fun outputToolFoldersAndLocalFilesAreNoFault() {
        files("build.gradle.kts", "build/a.class", "reader/build.gradle.kts", "reader/build/b.jar", ".git/config", ".gradle/c", "local.properties", "run.log")

        val tree = CommittedFileTree(root, setOf("build.gradle.kts", "reader/build.gradle.kts"))

        assertThat(tree.faults).isEmpty()
        assertThat(tree.paths).containsExactly("build.gradle.kts", "reader/build.gradle.kts")
    }

    @Test
    fun aFileGitHasInAnOutputFolderIsStillChecked() {
        files("build.gradle.kts", "build/forced.txt")

        val tree = CommittedFileTree(root, setOf("build.gradle.kts", "build/forced.txt"))

        assertThat(tree.paths).contains("build/forced.txt")
    }
}
