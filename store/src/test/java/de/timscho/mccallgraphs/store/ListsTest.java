package de.timscho.mccallgraphs.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The two lists that come from elsewhere, right and wrong. */
class ListsTest {

    private static final GraphName GRAPH = new GraphName("client", "26.3", 1);
    private static final String SUM = "0f".repeat(32);
    private static final String LIST = "form\t1\ngraph\tclient-26.3-1\n"
            + "published\tcontents.tsv\t-\t9\t" + SUM + "\n"
            + "program\tclient.jar\thttps://example.org/client.jar\t9\t" + SUM + "\n"
            + "library\tgson-2.14.0.jar\thttps://example.org/gson.jar\t9\t" + SUM + "\n"
            + "runtime\trelease\thttps://example.org/release\t9\t" + SUM + "\n"
            + "runtime\tlib/modules\thttps://example.org/modules\t9\t" + SUM + "\n"
            + "solver\tsolve-0.1.0.jar\t-\t9\t" + SUM + "\n";

    @Test
    void readsAWholeList() throws StoreException {
        final ReleaseList list = ReleaseList.read(LIST, GRAPH);
        assertThat(list.of(ReleaseList.Role.LIBRARY))
                .singleElement()
                .satisfies(one -> assertThat(one.name()).isEqualTo("gson-2.14.0.jar"));
    }

    /** An old graph put up under a new name has a good signature, too. */
    @Test
    void refusesTheListOfAnotherGraph() {
        assertThatExceptionOfType(StoreException.class)
                .isThrownBy(() -> ReleaseList.read(LIST, new GraphName("client", "26.3", 2)))
                .withMessageContaining("not that of client-26.3-2");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "../client.jar",
                "..\\client.jar",
                "/client.jar",
                "C:client.jar",
                "client.jar:stream.jar",
                ".jar",
                "client",
                "a b.jar",
                ""
            })
    void refusesANameThatIsNoPlainOne(final String name) {
        refused(LIST.replace("\tclient.jar\t", "\t" + name + "\t"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"form\t1\n", "published\t", "program\t", "runtime\tlib/modules", "solver\t"})
    void refusesAListWithoutARowThatIsNeeded(final String start) {
        refused(LIST.lines()
                .filter(row -> !(row + "\n").startsWith(start))
                .reduce("", (text, row) -> text + row + "\n"));
    }

    @Test
    void refusesOtherRows() {
        refused(LIST + "runtime\tlib/jrt-fs.jar\t-\t9\t" + SUM + "\n");
        refused(LIST + "library\tGSON-2.14.0.jar\t-\t9\t" + SUM + "\n");
        refused(LIST + "library\tother.jar\t-\t-9\t" + SUM + "\n");
        refused(LIST + "script\tother.jar\t-\t9\t" + SUM + "\n");
        refused(LIST + "library\tother.jar\t-\t9\n");
        refused("");
    }

    @Test
    void readsALockFile() throws StoreException {
        final LockFile lock = LockFile.read("# comment\n\nclient-26.3-1\t9000\t" + SUM + "\n");

        assertThat(lock.pin(GRAPH)).isEqualTo(new LockFile.Pin(GRAPH, 9000, SUM));
        assertThatExceptionOfType(StoreException.class)
                .isThrownBy(() -> lock.pin(new GraphName("client", "26.2", 1)))
                .withMessageContaining("no row for client-26.2-1");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "client-26.3-1",
                "client-26.3-1\t9000\t0f0f",
                "client-26.3-1 9000 0f0f",
                "client-26.3-1\t0\tSUM",
                "client-26.3-1\t9000000000\tSUM",
                "client-26.3-0\t9000\tSUM",
                "../client-26.3-1\t9000\tSUM",
                "client-26.3-1\t9000\tSUM\nclient-26.3-1\t9001\tSUM"
            })
    void refusesAnotherLockFile(final String text) {
        assertThatExceptionOfType(StoreException.class).isThrownBy(() -> LockFile.read(text.replace("SUM", SUM)));
    }

    private static void refused(final String list) {
        assertThatExceptionOfType(StoreException.class).isThrownBy(() -> ReleaseList.read(list, GRAPH));
    }
}
