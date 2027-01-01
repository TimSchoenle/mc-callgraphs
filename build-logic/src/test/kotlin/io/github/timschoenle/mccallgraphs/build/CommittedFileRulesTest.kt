package io.github.timschoenle.mccallgraphs.build

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The planted texts are put together here, as this file is checked by the same rules. */
class CommittedFileRulesTest {

    private val rules = CommittedFileRules(PrivateWords.of(listOf("part mordant", "word crew7")))

    private fun faults(line: String): List<String> = rules.faultsOfText("docs/a.md", "first line\n$line\n")

    @Test
    fun aPathOfSomebodysComputerIsRefusedWithItsLine() {
        for (planted in listOf("D" + ":/work/tree", "see D" + ":\\work\\tree", "/ho" + "me/somebody/x", "/c/Us" + "ers/somebody")) {
            assertThat(faults(planted)).describedAs(planted).singleElement().asString().startsWith("docs/a.md:2: a path")
        }
    }

    @Test
    fun aMailAddressASessionLinkAndAReferenceNumberAreRefused() {
        val planted = listOf(
            "somebody@" + "example.org",
            "Cla" + "ude-Session: x",
            "see https://cla" + "ude.ai/code/session_1",
            "by R" + "12-P7",
        )
        for (line in planted) {
            assertThat(faults(line)).describedAs(line).hasSize(1)
        }
    }

    @Test
    fun aPrivateWordIsRefusedAndNeverNamed() {
        assertThat(faults("the Mordant reader")).containsExactly("docs/a.md:2: a private word")
        assertThat(faults("crew70 and screw7")).isEmpty()
    }

    @Test
    fun aFileWithAPrivateWordInItsPathIsNamedByTheFolderAbove() {
        assertThat(rules.faultsOfText("docs/mordant/crew7.md", "x\ncrew7"))
            .containsExactly("a file below 'docs/': a private word in its name", "a file below 'docs/':2: a private word")
        assertThat(rules.faultOfBinary("mordant.jar", byteArrayOf(0))).startsWith("a file below '/': a binary file")
    }

    @Test
    fun aCommitMessageMayNameItsAuthorsButNoSession() {
        val people = "feat: a reader\n\nCo-Authored-By: Somebody <somebody@" + "example.org>\n"

        assertThat(rules.faultsOfMessage("abc1234", people)).isEmpty()
        for (planted in listOf("Cla" + "ude-Session: x", "mordant")) {
            assertThat(rules.faultsOfMessage("abc1234", people + planted)).describedAs(planted).singleElement().asString()
                .startsWith("commit abc1234:4: a ")
        }
    }

    @Test
    fun ordinaryTextPasses() {
        for (line in listOf(
            "https://example.org/a:b",
            "uses: actions/checkout@" + "3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1",
            "a method `owner#name(descriptor)` at 5@12",
            "@NullMarked",
            "client-26.3-1",
        )) {
            assertThat(faults(line)).describedAs(line).isEmpty()
        }
    }

    @Test
    fun aBinaryFileIsRefusedUnlessItIsTheOfficialWrapper() {
        val anything = byteArrayOf(0, 1, 2)

        assertThat(rules.faultOfBinary("client.jar", anything)).contains("a binary file")
        assertThat(rules.faultOfBinary("gradle/wrapper/gradle-wrapper.jar", anything)).contains("not the official wrapper")
    }
}
