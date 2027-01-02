package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The option {@code context-classes}: the further classes the scope selector gives contexts. */
class ContextClassesOptionTest {

    private static final String SCOPE_HYBRID = "cs:1-scopeHybrid;";

    @Test
    void readsTheListOfInternalNamePrefixesInItsOrder() {
        final String canonical = CallGraphKey.canonicalOptions(
                "cs:1-scopeHybrid;context-classes:[java/lang/invoke/,java/io/ObjectStreamClass];only-app:false");

        assertThat(CallGraphRun.contextClassesOption(canonical))
                .containsExactly("java/lang/invoke/", "java/io/ObjectStreamClass");
    }

    @Test
    void handsTheAnalysisTheOptionsWithoutItsOwnPairWhichTheAnalysisRefuses() {
        final String canonical =
                CallGraphKey.canonicalOptions("cs:1-scopeHybrid;context-classes:[java/lang/invoke/];only-app:false");

        assertThat(CallGraphRun.taieOptions(canonical)).isEqualTo("cs:1-scopeHybrid;only-app:false");
        assertThat(CallGraphRun.taieOptions("cs:ci;only-app:true")).isEqualTo("cs:ci;only-app:true");
    }

    @Test
    void namesNoClassWithoutTheOption() {
        assertThat(CallGraphRun.contextClassesOption(CallGraphKey.canonicalOptions("cs:1-scopeHybrid;only-app:false")))
                .isEmpty();
    }

    @Test
    void refusesTheOptionUnderContextsThatDoNotReadIt() {
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption(
                        CallGraphKey.canonicalOptions("cs:1-hybrid;context-classes:[java/lang/invoke/]")))
                .as("only the scope selector reads it; elsewhere it would change the key and not the graph")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scopeHybrid");
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption("context-classes:[java/lang/invoke/]"))
                .as("nor without contexts")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scopeHybrid");
    }

    @Test
    void refusesAValueThatIsNoListOfInternalNamePrefixes() {
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption(
                        CallGraphKey.canonicalOptions(SCOPE_HYBRID + "context-classes:java/lang/invoke/")))
                .as("no list")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("[prefix,...]");
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption(
                        CallGraphKey.canonicalOptions(SCOPE_HYBRID + "context-classes:[java.lang.invoke.]")))
                .as("a binary name instead of an internal one")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("java.lang.invoke.");
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption(
                        CallGraphKey.canonicalOptions(SCOPE_HYBRID + "context-classes:[java/lang/invoke/,]")))
                .as("an empty prefix, which would give every analysed method a context")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-empty");
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption(
                        CallGraphKey.canonicalOptions(SCOPE_HYBRID + "context-classes:[]")))
                .as("an empty list")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-empty");
        assertThatThrownBy(() -> CallGraphRun.contextClassesOption(
                        CallGraphKey.canonicalOptions(SCOPE_HYBRID + "context-classes:[java/lang/invoke/, java/io/]")))
                .as("white space inside the list, which would give the same list a second key")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("white space");
    }
}
