package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The client methods library-only paths reach, on graphs whose client nodes start with {@code c}. */
class LibraryPassagesTest {

    /** A graph by adjacency, counting how often each node's callees are read. */
    private static final class Graph {

        private final Map<String, List<String>> edges = new HashMap<>();
        private final Map<String, Integer> reads = new HashMap<>();
        private final Set<String> unresolved = new HashSet<>();
        private final List<String> asked = new ArrayList<>();

        Graph edge(final String caller, final String... callees) {
            this.edges.computeIfAbsent(caller, key -> new ArrayList<>()).addAll(List.of(callees));
            return this;
        }

        /** Marks nodes as holding a call the analysis left unresolved. */
        Graph unresolved(final String... nodes) {
            this.unresolved.addAll(List.of(nodes));
            return this;
        }

        List<String> callees(final String node) {
            this.reads.merge(node, 1, Integer::sum);
            return this.edges.getOrDefault(node, List.of());
        }

        boolean holdsUnresolved(final String node) {
            this.asked.add(node);
            return this.unresolved.contains(node);
        }

        LibraryPassages<String> passages() {
            return new LibraryPassages<>(this::callees, node -> node.startsWith("c"), this::holdsUnresolved);
        }
    }

    private static List<String> names(final LibraryPassages<String> passages, final int[] ids) {
        final List<String> names = new ArrayList<>();
        for (final int id : ids) {
            names.add(passages.client(id));
        }
        return names;
    }

    @Test
    void aPathStopsAtItsFirstClientMethod() {
        final Graph graph = new Graph().edge("lA", "cOne").edge("cOne", "lB").edge("lB", "cTwo");
        final LibraryPassages<String> passages = graph.passages();

        assertThat(names(passages, passages.of("lA")))
                .as("what the client method calls is its own sites' edges")
                .containsExactly("cOne");
        assertThat(graph.reads).doesNotContainKey("cOne");
    }

    @Test
    void aCycleOfLibraryMethodsSharesItsPassages() {
        final Graph graph =
                new Graph().edge("lA", "lB", "cOne").edge("lB", "lA", "lC").edge("lC", "cTwo");
        final LibraryPassages<String> passages = graph.passages();

        final int[] first = passages.of("lA");
        assertThat(names(passages, first)).containsExactlyInAnyOrder("cOne", "cTwo");
        assertThat(passages.of("lB")).as("one component, one set").isSameAs(first);
        assertThat(names(passages, passages.of("lC"))).containsExactly("cTwo");
    }

    @Test
    void aSharedSubgraphIsWalkedOnceAndAComponentAddingNothingSharesItsSuccessorsSet() {
        // lTop reaches the hub lHub through lLeft and lRight; lRight adds cRight; a later root lLate reaches the hub
        // too.
        final Graph graph = new Graph()
                .edge("lTop", "lLeft", "lRight")
                .edge("lLeft", "lHub")
                .edge("lRight", "lHub", "cRight")
                .edge("lHub", "cOne", "cTwo")
                .edge("lLate", "lHub", "lLeft");
        final LibraryPassages<String> passages = graph.passages();

        assertThat(names(passages, passages.of("lTop"))).containsExactlyInAnyOrder("cOne", "cTwo", "cRight");
        final int[] hub = passages.of("lHub");
        assertThat(names(passages, hub)).containsExactlyInAnyOrder("cOne", "cTwo");
        assertThat(passages.of("lLeft")).as("adds nothing to its one successor").isSameAs(hub);
        assertThat(names(passages, passages.of("lRight"))).containsExactlyInAnyOrder("cOne", "cTwo", "cRight");
        assertThat(passages.of("lLate")).as("two successors with one set").isSameAs(hub);
        assertThat(graph.reads)
                .as("each library method's callees read once over every root")
                .containsOnlyKeys("lTop", "lLeft", "lRight", "lHub", "lLate")
                .allSatisfy((node, count) -> assertThat(count).as(node).isEqualTo(1));
    }

    @Test
    void componentsThatReachTheSameClientMethodsApartShareOneSet() {
        // lLeft and lRight each compute the set from their own callees; lTop then has two successors with one set.
        final Graph graph = new Graph()
                .edge("lLeft", "cOne", "cTwo")
                .edge("lRight", "cTwo", "cOne")
                .edge("lOther", "cOne")
                .edge("lTop", "lLeft", "lRight");
        final LibraryPassages<String> passages = graph.passages();

        final int[] left = passages.of("lLeft");
        assertThat(names(passages, left)).containsExactly("cOne", "cTwo");
        assertThat(passages.of("lRight")).as("an equal set").isSameAs(left);
        assertThat(passages.of("lTop")).as("two successors with equal sets").isSameAs(left);
        assertThat(names(passages, passages.of("lOther"))).containsExactly("cOne");
    }

    @Test
    void theAnswerDoesNotDependOnTheOrderOfTheRoots() {
        final Graph graph = new Graph()
                .edge("lTop", "lLeft", "lRight")
                .edge("lLeft", "lRight", "cLeft")
                .edge("lRight", "lLeft", "lDeep")
                .edge("lDeep", "cDeep");
        final LibraryPassages<String> forward = graph.passages();
        final LibraryPassages<String> backward = new Graph()
                .edge("lTop", "lLeft", "lRight")
                .edge("lLeft", "lRight", "cLeft")
                .edge("lRight", "lLeft", "lDeep")
                .edge("lDeep", "cDeep")
                .passages();

        final List<String> deepFirst = names(backward, backward.of("lDeep"));
        final List<String> rightLater = names(backward, backward.of("lRight"));

        assertThat(names(forward, forward.of("lTop"))).containsExactlyInAnyOrder("cLeft", "cDeep");
        assertThat(names(forward, forward.of("lRight"))).containsExactlyInAnyOrder("cLeft", "cDeep");
        assertThat(deepFirst).containsExactly("cDeep");
        assertThat(rightLater).containsExactlyInAnyOrder("cLeft", "cDeep");
    }

    @Test
    void aLibraryMethodWithoutClientCalleesHasNone() {
        final LibraryPassages<String> passages = new Graph().edge("lA", "lB").passages();

        assertThat(passages.of("lA")).isEmpty();
        assertThat(passages.of("lUnknown")).isEmpty();
    }

    @Test
    void aClientMethodIsRefused() {
        assertThatThrownBy(() -> new Graph().passages().of("cOne")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Graph().passages().incomplete("cOne"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUnresolvedCallInTheLibraryClosureMakesThePassagesOfEveryLibraryNodeReachingItIncomplete() {
        // lTop reaches the unresolved lLeaf through lMid and through the cycle lCycle/lBack; lSide reaches only cSide.
        final Graph graph = new Graph()
                .edge("lTop", "lMid", "cOne", "lSide")
                .edge("lMid", "lCycle")
                .edge("lCycle", "lBack")
                .edge("lBack", "lCycle", "lLeaf")
                .edge("lLeaf", "cLeaf")
                .edge("lSide", "cSide")
                .unresolved("lLeaf");
        final LibraryPassages<String> passages = graph.passages();

        assertThat(passages.incomplete("lTop"))
                .as("two library calls above the unresolved one")
                .isTrue();
        assertThat(passages.incomplete("lMid")).isTrue();
        assertThat(passages.incomplete("lCycle"))
                .as("a member of a component whose successor is incomplete")
                .isTrue();
        assertThat(passages.incomplete("lBack")).isTrue();
        assertThat(passages.incomplete("lLeaf"))
                .as("the node holding the unresolved call itself")
                .isTrue();
        assertThat(passages.incomplete("lSide"))
                .as("its closure holds no unresolved call")
                .isFalse();
        assertThat(names(passages, passages.of("lTop")))
                .as("the resolved passages stay as they are")
                .containsExactlyInAnyOrder("cOne", "cLeaf", "cSide");
    }

    @Test
    void anUnresolvedCallBeyondAClientMethodBelongsToThatMethodsOwnSites() {
        final Graph graph = new Graph().edge("lA", "cOne").edge("cOne", "lBad").unresolved("lBad", "cOne");
        final LibraryPassages<String> passages = graph.passages();

        assertThat(passages.incomplete("lA"))
                .as("the path stops at its first client method")
                .isFalse();
        assertThat(graph.asked).as("a client node is never asked").containsExactly("lA");
        assertThat(passages.incomplete("lBad")).isTrue();
    }

    @Test
    void incompletenessDoesNotDependOnTheOrderOfTheRoots() {
        final Graph graph = new Graph()
                .edge("lTop", "lLeft", "lRight")
                .edge("lLeft", "lDeep")
                .edge("lRight", "cRight")
                .unresolved("lDeep");
        final LibraryPassages<String> deepFirst = graph.passages();

        assertThat(deepFirst.incomplete("lDeep")).isTrue();
        assertThat(deepFirst.incomplete("lRight")).isFalse();
        assertThat(deepFirst.incomplete("lTop"))
                .as("its successor was completed by an earlier root")
                .isTrue();
        assertThat(graph.passages().incomplete("lTop"))
                .as("one walk from the top")
                .isTrue();
        assertThat(graph.asked)
                .as("each library node asked at most once per computation, and one whose successor is already"
                        + " incomplete (lLeft above lDeep, lTop above lLeft) not at all")
                .containsExactlyInAnyOrder("lDeep", "lRight", "lDeep", "lRight");
    }

    @Test
    void aComponentKnownIncompleteAsksNoFurtherMember() {
        // lA and lB form one component; whichever member is asked first holds an unresolved call.
        final Graph graph = new Graph().edge("lA", "lB").edge("lB", "lA").unresolved("lA", "lB");
        final LibraryPassages<String> passages = graph.passages();

        assertThat(passages.incomplete("lA")).isTrue();
        assertThat(passages.incomplete("lB")).isTrue();
        assertThat(graph.asked)
                .as("the second member is not asked once the first made the component incomplete")
                .hasSize(1);
    }
}
