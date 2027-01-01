package io.github.timschoenle.mccallgraphs.build

/**
 * Words and patterns that may not stand in this repository, and whose list may not stand here either. It is a text file
 * outside, with one entry in each row:
 *
 * - `word <text>`: refused as a whole word and as a part of a name such as `OneTwoThree`, in any case;
 * - `part <text>`: refused inside a longer word too;
 * - `pattern <regular expression>`: refused wherever it is found in a line, in any case.
 *
 * Empty rows and rows that begin with `#` are left out. No answer and no fault of this class names an entry.
 */
class PrivateWords private constructor(
    private val words: Set<String>,
    private val parts: List<String>,
    private val patterns: List<Regex>,
) {

    /** Whether an entry of the list stands in the line. */
    fun standIn(line: String): Boolean = patterns.any { it.containsMatchIn(line) } ||
        TOKEN.findAll(line).any { token -> isPrivate(token.value) }

    private fun isPrivate(token: String): Boolean {
        val lower = token.lowercase()
        return lower in words || parts.any { it in lower } || CAMEL_PART.findAll(token).any { it.value.lowercase() in words }
    }

    companion object {
        private val TOKEN = Regex("[A-Za-z][A-Za-z0-9]*")
        private val CAMEL_PART = Regex("[A-Z]+(?![a-z])|[A-Z]?[a-z]+[0-9]*")
        private val ROW = Regex("(word|part|pattern) (\\S.*)")

        /** The list for who has none: nothing is private. */
        val NONE = PrivateWords(emptySet(), emptyList(), emptyList())

        /** Reads the rows of the file. A row it cannot read is named by its number only. */
        fun of(rows: List<String>): PrivateWords {
            val entries = rows.mapIndexed { index, row -> index + 1 to row.trim() }
                .filter { (_, row) -> row.isNotEmpty() && !row.startsWith("#") }
                .map { (number, row) ->
                    val match = requireNotNull(ROW.matchEntire(row)) { "the list of private words: row $number cannot be read" }
                    match.groupValues[1] to match.groupValues[2]
                }
            require(entries.isNotEmpty()) { "the list of private words holds no entry" }
            fun all(kind: String) = entries.filter { it.first == kind }.map { it.second }
            return PrivateWords(
                all("word").map { it.lowercase() }.toSet(),
                all("part").map { it.lowercase() },
                all("pattern").map { Regex(it, RegexOption.IGNORE_CASE) },
            )
        }
    }
}
