package io.github.timschoenle.mccallgraphs.build

import java.security.MessageDigest
import java.util.HexFormat

/**
 * What no committed file and no commit message may hold: a path of somebody's computer, a mail address, a link to a
 * session of an assistant, an internal reference number, or a private word if the list of them is at hand.
 *
 * A fault names the file, the line and the kind, never the text found.
 */
class CommittedFileRules(private val privateWords: PrivateWords) {

    /** The faults of a text file, each with its path and line. */
    fun faultsOfText(path: String, text: String): List<String> {
        val shown = shown(path)
        val faults = mutableListOf<String>()
        if (shown != path) {
            faults += "$shown: a private word in its name"
        }
        text.lineSequence().forEachIndexed { index, line ->
            for ((what, pattern) in PATTERNS) {
                if (pattern.containsMatchIn(line)) {
                    faults += "$shown:${index + 1}: $what"
                }
            }
            if (privateWords.standIn(line)) {
                faults += "$shown:${index + 1}: a private word"
            }
        }
        return faults
    }

    /** The faults of a commit message. The lines that name who worked on it may hold a mail address, as Git wants it. */
    fun faultsOfMessage(commit: String, message: String): List<String> =
        faultsOfText("commit $commit", message.lineSequence().joinToString("\n") { if (PEOPLE.containsMatchIn(it)) "" else it })

    /** The fault of a file that is not text, if it is not the Gradle wrapper this repository was made with. */
    fun faultOfBinary(path: String, content: ByteArray): String? = when {
        path != WRAPPER -> "${shown(path)}: a binary file; only the Gradle wrapper may be one"
        sha256(content) != WRAPPER_SHA256 -> "$path: not the official wrapper of the pinned Gradle version"
        else -> null
    }

    /** The path, or the last folder above it that can be named if a private word stands in it. */
    private fun shown(path: String): String {
        if (!privateWords.standIn(path)) {
            return path
        }
        val above = generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
            .first { it.isEmpty() || !privateWords.standIn(it) }
        return "a file below '$above/'"
    }

    private companion object {
        const val WRAPPER = "gradle/wrapper/gradle-wrapper.jar"
        const val WRAPPER_SHA256 = "7a9ce74cff467ca1bf60a4fcd9f05185acceda4d0f382434d393e17864262c5d"

        val PEOPLE = Regex("^[A-Z][a-z]+(-[a-z]+)?-by: ", RegexOption.IGNORE_CASE)

        // Written so that no pattern matches this file.
        val PATTERNS = listOf(
            "a path on a Windows drive" to Regex("(?<![A-Za-z0-9])[A-Za-z]:(?:\\\\|/(?!/))[^\\s\"'`]*"),
            "a path of a home directory" to Regex("(?<![\\w.])/(?:home|Users|[a-z]/Users)/[^\\s\"'`]+"),
            "a mail address" to Regex("[\\w.+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}"),
            "a link to a session of an assistant" to Regex("C[l]aude-Session:|c[l]aude\\.ai/code[/]\\S+"),
            "an internal reference number" to Regex("\\b[A-Z][0-9]{2,3}-[A-Z]{1,3}[0-9]+\\b"),
        )

        fun sha256(content: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))
    }
}
