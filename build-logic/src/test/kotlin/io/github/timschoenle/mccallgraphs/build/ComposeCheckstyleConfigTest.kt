package io.github.timschoenle.mccallgraphs.build

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test

class ComposeCheckstyleConfigTest {

    @Test
    fun theFiltersFollowTheOpeningTagOfTheTreeWalkerAndTheRulesStayUnchanged() {
        val rules = "<module name=\"Checker\">\n<module name=\"TreeWalker\">\n<module name=\"Indentation\"/>\n</module>\n</module>"

        assertThat(ComposeCheckstyleConfig.insertFilters(rules, "<module name=\"Filter\"/>\n\n"))
            .isEqualTo(rules.replace("TreeWalker\">", "TreeWalker\">\n<module name=\"Filter\"/>"))
    }

    @Test
    fun aRulesetWithoutATreeWalkerOrWithTwoIsRefused() {
        val one = "<module name=\"TreeWalker\"></module>"
        for (rules in listOf("<module name=\"Checker\"/>", one + one)) {
            assertThatThrownBy { ComposeCheckstyleConfig.insertFilters(rules, "") }.isInstanceOf(GradleException::class.java)
        }
    }

    @Test
    fun theFiltersOfThisBuildAreThere() {
        assertThat(ComposeCheckstyleConfig.projectFilters()).contains("SuppressionXpathSingleFilter").doesNotContain("<?xml")
    }
}
