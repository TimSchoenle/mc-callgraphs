package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pointer census plugin on a fixture that looks up the members of a class by reflection, the JDK analysed with the
 * client profile's reflection options: the run with the plugin writes the same call graph as the run without it, the
 * run without it writes no census, and the census counts every pointer kind and finds the meta objects the reflection
 * model gives {@code main}'s variables (the member array and the field looked up by name), and the meta site census
 * attributes every member meta object to a call site, with the receiver's source (a class constant, a getClass call).
 */
@SlowTest
class PointerCensusPluginTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;

            final class Box { Object a; Object b; void m() { } }

            public final class Driver {
                public static void main(String[] args) throws Exception {
                    Box box = new Box();
                    Field[] all = Box.class.getDeclaredFields();
                    Field one = Box.class.getDeclaredField("a");
                    one.set(box, new Object());
                    Object any = box;
                    Method[] methods = any.getClass().getDeclaredMethods();
                    keep(all, one, methods);
                }

                static void keep(Field[] all, Field one, Method[] methods) { }
            }
            """;

    private static final String MAIN = "fixture/Driver#main([Ljava/lang/String;)V";
    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;reflection-members:true;plugins:[";
    /** Tai-e's lazy members on every call site (the threshold of eager receiver classes 0). */
    private static final String LAZY = "reflection-members-lazy:0;";

    @TempDir
    Path root;

    @Test
    void countsThePointerKindsAndTheMetaObjectsAndChangesNoResult() throws IOException {
        final Path jar = VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", FIXTURE);

        final Path plain = this.analyse(jar, "plain", CallGraphDump.class.getName() + "]");
        final Path measured;
        System.setProperty(PointerCensusPlugin.TOP, "1000000");
        try {
            measured = this.analyse(
                    jar, "measured", PointerCensusPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]");
        } finally {
            System.clearProperty(PointerCensusPlugin.TOP);
        }

        final List<Path> plainFiles = files(plain);
        assertThat(files(measured))
                .as("the plugin writes nothing into the graph's directory")
                .isEqualTo(plainFiles);
        for (final Path file : plainFiles) {
            assertThat(Files.readAllBytes(measured.resolve(file)))
                    .as(file.toString())
                    .isEqualTo(Files.readAllBytes(plain.resolve(file)));
        }
        assertThat(Files.exists(this.root.resolve("plain" + PointerCensusPlugin.DIRECTORY_SUFFIX)))
                .as("without the plugin no census")
                .isFalse();

        final List<String> rows = Files.readAllLines(
                this.root
                        .resolve("measured" + PointerCensusPlugin.DIRECTORY_SUFFIX)
                        .resolve(PointerCensusPlugin.FINAL),
                StandardCharsets.UTF_8);
        final List<String> header = List.of(rows.get(0).split("\t", -1));
        assertThat(rows.stream().filter(row -> row.startsWith("kind\t")).map(row -> key(row)))
                .as("every pointer kind the fixture creates")
                .contains("CSVar", "InstanceField", "ArrayIndex", "StaticField");
        final String[] main = rows.stream()
                .filter(row -> row.startsWith("method\t") && key(row).equals(MAIN))
                .findFirst()
                .orElseThrow()
                .split("\t", -1);
        assertThat(Long.parseLong(main[header.indexOf(PointerCensusPlugin.Category.META_ARRAY.name())]))
                .as("the member array of Box in main's variable")
                .isPositive();
        assertThat(Long.parseLong(main[header.indexOf(PointerCensusPlugin.Category.META_FIELD.name())]))
                .as("the Field objects of Box in main's variables")
                .isPositive();
        assertThat(Long.parseLong(main[header.indexOf("meta")]))
                .isPositive()
                .isLessThanOrEqualTo(Long.parseLong(main[header.indexOf("objects")]));

        final List<String> metaRows = Files.readAllLines(
                this.root
                        .resolve("measured" + PointerCensusPlugin.DIRECTORY_SUFFIX)
                        .resolve(MetaSiteCensus.FILE),
                StandardCharsets.UTF_8);
        assertThat(metaRows.stream().filter(row -> row.startsWith("# total\t")))
                .as("every member meta object comes from a counted call site")
                .singleElement(InstanceOfAssertFactories.STRING)
                .contains("\tunattributed=0");
        final List<String> columns = List.of(MetaSiteCensus.HEADER.split("\t", -1));
        assertThat(site(metaRows, columns, "getDeclaredFields"))
                .as("Box.class.getDeclaredFields(): both fields of the one constant class (the JDK's own reflection on"
                        + " the classes it serializes produces them too, so neither is exclusive)")
                .containsEntry("source", "ldc")
                .containsEntry("receiver_classes", "1")
                .containsEntry("meta", "2")
                .containsEntry("member_classes", "1");
        assertThat(site(metaRows, columns, "getDeclaredField"))
                .as("Box.class.getDeclaredField(\"a\"): field a, which the array site also produced")
                .containsEntry("source", "ldc")
                .containsEntry("meta", "1")
                .containsEntry("meta_exclusive", "0");
        assertThat(site(metaRows, columns, "getDeclaredMethods"))
                .as("any.getClass().getDeclaredMethods(): Box.m by the receiver's getClass")
                .containsEntry("source", "getClass")
                .containsEntry("receiver_classes", "1")
                .containsEntry("meta", "1")
                .containsEntry("member_classes", "1");
    }

    /**
     * With Tai-e's lazy members on every call site ({@value #LAZY}) each call site's members lie in one placeholder per
     * call context: the run writes the call graph of the run with eager members, the census counts the placeholders in
     * their own category, and the meta site census counts each site's placeholders and the members they stand for.
     */
    @Test
    void countsTheLazyMemberPlaceholdersWithTheirMembers() throws IOException {
        final Path jar = VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", FIXTURE);

        final Path eager = this.analyse(jar, "eager", CallGraphDump.class.getName() + "]");
        final Path lazy;
        System.setProperty(PointerCensusPlugin.TOP, "1000000");
        try {
            lazy = this.analyse(
                    jar,
                    "lazy",
                    LAZY + OPTIONS,
                    PointerCensusPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]");
        } finally {
            System.clearProperty(PointerCensusPlugin.TOP);
        }

        final List<Path> eagerFiles = files(eager);
        assertThat(files(lazy)).isEqualTo(eagerFiles);
        for (final Path file : eagerFiles) {
            assertThat(Files.readAllBytes(lazy.resolve(file)))
                    .as(file.toString())
                    .isEqualTo(Files.readAllBytes(eager.resolve(file)));
        }

        final Path census = this.root.resolve("lazy" + PointerCensusPlugin.DIRECTORY_SUFFIX);
        final List<String> rows = Files.readAllLines(census.resolve(PointerCensusPlugin.FINAL), StandardCharsets.UTF_8);
        final List<String> header = List.of(rows.get(0).split("\t", -1));
        final String[] main = rows.stream()
                .filter(row -> row.startsWith("method\t") && key(row).equals(MAIN))
                .findFirst()
                .orElseThrow()
                .split("\t", -1);
        assertThat(Long.parseLong(main[header.indexOf(PointerCensusPlugin.Category.LAZY_PLACEHOLDER.name())]))
                .as("the placeholder of field a in main's variables")
                .isPositive();
        assertThat(List.of(
                        main[header.indexOf(PointerCensusPlugin.Category.META_FIELD.name())],
                        main[header.indexOf(PointerCensusPlugin.Category.META_METHOD.name())]))
                .as("no concrete member object in main's variables")
                .containsExactly("0", "0");

        final List<String> metaRows = Files.readAllLines(census.resolve(MetaSiteCensus.FILE), StandardCharsets.UTF_8);
        assertThat(metaRows.stream().filter(row -> row.startsWith("# total\t")))
                .singleElement(InstanceOfAssertFactories.STRING)
                .contains("\tunattributed=0");
        assertThat(metaRows.stream().filter(row -> row.startsWith("# lazy\t")))
                .singleElement(InstanceOfAssertFactories.STRING)
                .doesNotContain("\tplaceholders=0\t");
        final List<String> columns = List.of(MetaSiteCensus.HEADER.split("\t", -1));
        assertThat(site(metaRows, columns, "getDeclaredFields"))
                .as("Box.class.getDeclaredFields(): one placeholder for both fields of Box")
                .containsEntry("meta", "1")
                .containsEntry("placeholders", "1")
                .containsEntry("placeholder_members", "2")
                .containsEntry("member_classes", "1");
        assertThat(site(metaRows, columns, "getDeclaredField"))
                .as("Box.class.getDeclaredField(\"a\"): one placeholder for field a, its own site's")
                .containsEntry("meta", "1")
                .containsEntry("meta_exclusive", "1")
                .containsEntry("placeholders", "1")
                .containsEntry("placeholder_members", "1");
        assertThat(site(metaRows, columns, "getDeclaredMethods"))
                .as("any.getClass().getDeclaredMethods(): one placeholder for Box.m")
                .containsEntry("placeholders", "1")
                .containsEntry("placeholder_members", "1")
                .containsEntry("member_classes", "1");
    }

    /** The row of main's call site of the API in the meta site census, by column. */
    private static Map<String, String> site(final List<String> rows, final List<String> columns, final String api) {
        final String[] cells = rows.stream()
                .map(row -> row.split("\t", -1))
                .filter(row -> row.length == columns.size()
                        && row[0].startsWith(MAIN + "@")
                        && row[columns.indexOf("api")].equals(api))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no site of " + api + " in main: " + rows));
        final Map<String, String> byColumn = new HashMap<>();
        for (int i = 0; i < cells.length; i++) {
            byColumn.put(columns.get(i), cells[i]);
        }
        return byColumn;
    }

    private static String key(final String row) {
        return row.substring(row.lastIndexOf('\t') + 1);
    }

    private static List<Path> files(final Path directory) throws IOException {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile)
                    .map(directory::relativize)
                    .sorted()
                    .toList();
        }
    }

    private Path analyse(final Path jar, final String name, final String plugins) throws IOException {
        return this.analyse(jar, name, OPTIONS, plugins);
    }

    private Path analyse(final Path jar, final String name, final String options, final String plugins)
            throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                options + plugins,
                KEY);
        return out;
    }
}
