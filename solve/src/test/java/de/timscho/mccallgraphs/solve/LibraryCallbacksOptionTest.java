package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The option {@code context-library-callbacks}: call-site contexts for the library callback callers. */
class LibraryCallbacksOptionTest {

    @Test
    void isSetOnlyByTheValuesTrueAndClientSites() {
        assertThat(CallGraphRun.libraryCallbacksOption(
                        CallGraphKey.canonicalOptions("cs:1-scopeHybrid;context-library-callbacks:true")))
                .isEqualTo("true");
        assertThat(CallGraphRun.libraryCallbacksOption(
                        CallGraphKey.canonicalOptions("cs:1-scopeHybrid;context-library-callbacks:client-sites")))
                .isEqualTo("client-sites");
        assertThat(CallGraphRun.libraryCallbacksOption(CallGraphKey.canonicalOptions("cs:1-scopeHybrid")))
                .isEmpty();
        assertThatThrownBy(() -> CallGraphRun.libraryCallbacksOption(
                        CallGraphKey.canonicalOptions("cs:1-scopeHybrid;context-library-callbacks:false")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("only the values true and client-sites");
    }

    @Test
    void handsTheAnalysisTheOptionsWithoutItsOwnPairWhichTheAnalysisRefuses() {
        final String canonical =
                CallGraphKey.canonicalOptions("cs:1-scopeHybrid;context-library-callbacks:true;only-app:false");

        assertThat(CallGraphRun.taieOptions(canonical)).isEqualTo("cs:1-scopeHybrid;only-app:false");
    }

    @Test
    void refusesTheOptionUnderContextsThatDoNotReadIt() {
        assertThatThrownBy(() -> CallGraphRun.libraryCallbacksOption(
                        CallGraphKey.canonicalOptions("cs:1-hybrid;context-library-callbacks:true")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cs:k-scopeHybrid");
    }
}
