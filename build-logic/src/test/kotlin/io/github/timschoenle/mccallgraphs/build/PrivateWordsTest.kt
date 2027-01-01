package io.github.timschoenle.mccallgraphs.build

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class PrivateWordsTest {

    private val list = PrivateWords.of(listOf("# a comment", "", "part Mordant", "word crew7", "pattern \\bnote [0-9]+\\b"))

    @Test
    fun aPartIsFoundInsideAWordAndAWordOnlyAsAWhole() {
        for (line in listOf("Mordant", "de.some.mordant.core", "MordantReader", "themordantthing", "crew7", "the Crew7 page", "askCrew7")) {
            assertThat(list.standIn(line)).describedAs(line).isTrue()
        }
        for (line in listOf("crew70", "screw7", "ordinary text")) {
            assertThat(list.standIn(line)).describedAs(line).isFalse()
        }
    }

    @Test
    fun aPatternIsFoundInAnyCase() {
        assertThat(list.standIn("see Note 12 there")).isTrue()
        assertThat(list.standIn("see note twelve")).isFalse()
    }

    @Test
    fun aDamagedRowIsRefusedByItsNumberAndAnEmptyListIsNone() {
        assertThatThrownBy { PrivateWords.of(listOf("word crew7", "crew8")) }
            .hasMessageContaining("row 2")
            .hasMessageNotContaining("crew8")
        assertThatThrownBy { PrivateWords.of(listOf("# only a comment")) }.hasMessageContaining("no entry")
        assertThat(PrivateWords.NONE.standIn("Mordant crew7")).isFalse()
    }
}
