package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallGraphKeyTest {

    private static final String COMMAND = "./gradlew callGraph-test";

    @TempDir
    Path root;

    private CallGraphKey.Inputs base;

    private Path file(final String relative, final String text) throws IOException {
        final Path file = this.root.resolve(relative);
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    /** The directory the given number of levels above a file. */
    private static Path directory(final Path file, final int levels) {
        Path directory = file;
        for (int level = 0; level < levels; level++) {
            directory = Objects.requireNonNull(directory.getParent());
        }
        return directory;
    }

    @BeforeEach
    void inputs() throws IOException {
        this.base = new CallGraphKey.Inputs(
                this.file("client.jar", "client"),
                "fixture",
                List.of(new CallGraphKey.Library("g:lib:1", this.file("lib.jar", "lib"))),
                "25.0.1+1",
                directory(this.file("jdk/lib/modules", "modules"), 2),
                List.of(
                        new CallGraphKey.Library("g:analysis:1", this.file("analysis.jar", "analysis")),
                        new CallGraphKey.Library("g:reader:1", this.file("reader.jar", "reader"))),
                directory(this.file("sources/p/A.java", "class A {}"), 2),
                this.root.resolve("libraries"),
                "b:2;a:1",
                "p.Main",
                List.of("p/A#b()V", "p/A#a()V"),
                List.of("p/B#d()V", "p/B#c()V"),
                List.of("p/B", "p/A"));
    }

    private static List<String> key(final CallGraphKey.Inputs value) throws IOException {
        return CallGraphKey.compute(value);
    }

    private static CallGraphKey.Inputs withLibraries(
            final CallGraphKey.Inputs value, final List<CallGraphKey.Library> libraries) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                libraries,
                value.jdkVersion(),
                value.jdkHome(),
                value.analysis(),
                value.plugin(),
                value.libraryData(),
                value.options(),
                value.main(),
                value.entries(),
                value.roots(),
                value.scopes());
    }

    private static CallGraphKey.Inputs withAnalysis(
            final CallGraphKey.Inputs value, final List<CallGraphKey.Library> analysis) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                value.libraries(),
                value.jdkVersion(),
                value.jdkHome(),
                analysis,
                value.plugin(),
                value.libraryData(),
                value.options(),
                value.main(),
                value.entries(),
                value.roots(),
                value.scopes());
    }

    private static CallGraphKey.Inputs withJdk(final CallGraphKey.Inputs value, final String version) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                value.libraries(),
                version,
                value.jdkHome(),
                value.analysis(),
                value.plugin(),
                value.libraryData(),
                value.options(),
                value.main(),
                value.entries(),
                value.roots(),
                value.scopes());
    }

    private static CallGraphKey.Inputs withProfile(
            final CallGraphKey.Inputs value, final String options, final String main, final List<String> entries) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                value.libraries(),
                value.jdkVersion(),
                value.jdkHome(),
                value.analysis(),
                value.plugin(),
                value.libraryData(),
                options,
                main,
                entries,
                value.roots(),
                value.scopes());
    }

    private static CallGraphKey.Inputs withRoots(final CallGraphKey.Inputs value, final List<String> roots) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                value.libraries(),
                value.jdkVersion(),
                value.jdkHome(),
                value.analysis(),
                value.plugin(),
                value.libraryData(),
                value.options(),
                value.main(),
                value.entries(),
                roots,
                value.scopes());
    }

    private static CallGraphKey.Inputs withScopes(final CallGraphKey.Inputs value, final List<String> scopes) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                value.libraries(),
                value.jdkVersion(),
                value.jdkHome(),
                value.analysis(),
                value.plugin(),
                value.libraryData(),
                value.options(),
                value.main(),
                value.entries(),
                value.roots(),
                scopes);
    }

    @Test
    void keyHasOneSortedLinePerComponentAndNoPath() throws IOException {
        final List<String> key = key(this.base);

        assertThat(key).isSortedAccordingTo(CallGraphText.BYTE_ORDER);
        assertThat(key.stream().map(line -> line.split(" ", -1)[0]))
                .containsExactly(
                        "client",
                        "dump-plugin",
                        "entries",
                        "format",
                        "jdk",
                        "lib",
                        "options",
                        "solve-plugin",
                        "table",
                        "table",
                        "table",
                        "taie",
                        "taie",
                        "text-plugin");
        assertThat(key)
                .filteredOn(line -> line.startsWith("table "))
                .extracting(line -> line.split(" ", -1)[1])
                .containsExactly("foreign-uses.tsv", "unsafe-offset-uses.tsv", "upcalls.tsv");
        assertThat(key).contains("options a:1;b:2", "format " + CallGraphWriter.FORMAT);
        assertThat(key).anySatisfy(line -> assertThat(line).startsWith("lib g:lib:1 "));
        assertThat(key).anySatisfy(line -> assertThat(line).startsWith("taie g:reader:1 "));
        assertThat(key).anySatisfy(line -> assertThat(line).startsWith("jdk 25.0.1+1 "));
        assertThat(String.join("\n", key)).doesNotContain(this.root.toString()).doesNotContain("\\");
        assertThat(key(this.base)).isEqualTo(key);
    }

    @Test
    void optionsAndEntriesHaveACanonicalForm() throws IOException {
        final CallGraphKey.Inputs reordered =
                withProfile(this.base, " a:1 ; b:2 ;", this.base.main(), List.of("p/A#a()V", "p/A#b()V"));

        assertThat(key(reordered)).isEqualTo(key(this.base));
        assertThatThrownBy(() -> CallGraphKey.canonicalOptions("a:1;a:2")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CallGraphKey.canonicalOptions("novalue")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyChangedInputChangesItsComponent() throws IOException {
        this.changes("client", value -> this.rewrite(value, value.client(), "client 2"));
        this.changes(
                "lib g:lib:1",
                value -> this.rewrite(value, value.libraries().get(0).jar(), "lib 2"));
        this.changes("jdk", value -> this.rewrite(value, value.jdkHome().resolve("lib/modules"), "modules 2"));
        this.changes(
                "taie g:analysis:1",
                value -> this.rewrite(value, value.analysis().get(0).jar(), "analysis 2"));
        this.changes(
                "taie g:reader:1",
                value -> this.rewrite(value, value.analysis().get(1).jar(), "reader 2"));
        this.changes("solve-plugin", value -> this.rewrite(value, value.plugin().resolve("p/A.java"), "class A { }"));
        this.changes("solve-plugin", value -> this.rewrite(value, value.plugin().resolve("p/B.java"), "class B {}"));
        this.changes("jdk", value -> withJdk(value, "25.0.2+1"));
        this.changes("options", value -> withProfile(value, "a:1;b:3", value.main(), value.entries()));
        this.changes("entries", value -> withProfile(value, value.options(), "p.Other", value.entries()));
        this.changes("entries", value -> withProfile(value, value.options(), value.main(), List.of("p/A#a()V")));
        this.changes("entries", value -> withRoots(value, List.of("p/B#c()V")));
        this.changes("entries", value -> withRoots(value, List.of("p/A#a()V", "p/A#b()V", "p/B#c()V", "p/B#d()V")));
        this.changes("entries", value -> withScopes(value, List.of("p/A")));
        this.changes("entries", value -> withScopes(value, List.of("p/A", "p/B", "p/C")));
        this.changes(
                "taie g:analysis:1, taie g:analysis:2",
                value -> withAnalysis(
                        value,
                        List.of(
                                new CallGraphKey.Library(
                                        "g:analysis:2", value.analysis().get(0).jar()),
                                value.analysis().get(1))));
    }

    /** Writes a class file of a fixture class, with a constant of its own, at a path of the plugin's jar. */
    private CallGraphKey.Inputs classFile(final CallGraphKey.Inputs value, final String path, final int constant)
            throws IOException {
        final PluginFilesTest.Form form = PluginFilesTest.Form.base();
        Files.createDirectories(
                Objects.requireNonNull(value.plugin().resolve(path).getParent()));
        Files.write(
                value.plugin().resolve(path),
                PluginFilesTest.classFile(new PluginFilesTest.Form(
                        form.source(),
                        form.line(),
                        form.local(),
                        form.parameter(),
                        constant,
                        form.descriptor(),
                        form.annotated(),
                        form.reversed())));
        return value;
    }

    @Test
    void aDumpSideFileChangesOnlyTheDumpDigest() throws IOException {
        final String dump = "de/timscho/mccallgraphs/solve/dump/";
        this.changes("dump-plugin", value -> this.classFile(value, dump + "W.class", 1));
        this.changes("dump-plugin", value -> this.classFile(value, dump + "W.class", 2));
        this.changes("dump-plugin", value -> this.rewrite(value, value.plugin().resolve(dump + "m.tsv"), "m"));
        this.changes("solve-plugin", value -> this.classFile(value, "de/timscho/mccallgraphs/solve/V.class", 3));
        this.changes("solve-plugin", value -> this.classFile(value, "de/timscho/mccallgraphs/solve/dumpx/Y.class", 4));
        this.changes("solve-plugin", value -> this.classFile(value, "x/de/timscho/mccallgraphs/solve/dump/Z.class", 5));
    }

    @Test
    void theListOfEqualKeyLinesIsInNoLine() throws IOException {
        final String folder = "de/timscho/mccallgraphs/solve/";
        this.base = this.classFile(this.base, folder + "V.class", 3);
        final List<String> before = key(this.base);

        this.rewrite(this.base, this.base.plugin().resolve(folder + EqualKeyLines.RESOURCE), "# another list");

        assertThat(key(this.base)).isEqualTo(before);
    }

    @Test
    void aGraphWithTheSinglePluginLineIsStale() throws IOException {
        final Path directory = this.root.resolve("graph");
        final List<String> key = key(this.base);
        final List<String> old = new ArrayList<>();
        for (final String line : key) {
            if (line.startsWith("solve-plugin ")) {
                old.add("plugin " + line.substring("solve-plugin ".length()));
            } else if (!line.startsWith("dump-plugin ")) {
                old.add(line);
            }
        }
        new CallGraphWriter().write(directory, old);

        assertThat(CallGraphKey.isCurrent(directory, key)).isFalse();
        assertThatThrownBy(() -> CallGraphKey.requireCurrent(directory, key, COMMAND))
                .hasMessage("the call graph graph is not current (dump-plugin, plugin, solve-plugin changed); run: "
                        + COMMAND);
    }

    @Test
    void anAddedLibraryIsNamedAndACoordinateIsUnique() throws IOException {
        final List<CallGraphKey.Library> more = new ArrayList<>(this.base.libraries());
        more.add(new CallGraphKey.Library("g:other:1", this.file("other.jar", "other")));
        this.changes("lib g:other:1", value -> withLibraries(value, more));
        assertThatThrownBy(() -> key(withLibraries(
                        this.base,
                        List.of(
                                more.get(0),
                                new CallGraphKey.Library("g:lib:1", more.get(1).jar())))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> key(withAnalysis(this.base, List.of()))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anotherNameForTheSameJarsOfTheSolverKeepsAGraph() throws IOException {
        final Path first = this.file("first.jar", "first");
        final Path second = this.file("second.jar", "second");
        final Path directory = this.root.resolve("graph");
        new CallGraphWriter()
                .write(
                        directory,
                        key(withAnalysis(
                                this.base, List.of(jar("g:a:1/first.jar", first), jar("g:b:1/second.jar", second)))));

        final List<CallGraphKey.Library> same = List.of(jar("first.jar", first), jar("second.jar", second));
        assertThat(CallGraphKey.isCurrent(directory, key(withAnalysis(this.base, same))))
                .isTrue();
        final List<CallGraphKey.Library> fewer = List.of(jar("first.jar", first));
        assertThatThrownBy(() -> CallGraphKey.requireCurrent(directory, key(withAnalysis(this.base, fewer)), COMMAND))
                .hasMessageContaining("(taie g:b:1/second.jar changed)");
        final List<CallGraphKey.Library> more = new ArrayList<>(same);
        more.add(jar("third.jar", this.file("third.jar", "third")));
        assertThatThrownBy(() -> CallGraphKey.requireCurrent(directory, key(withAnalysis(this.base, more)), COMMAND))
                .hasMessageContaining("(taie third.jar changed)");
        this.file("second.jar", "seconD");
        assertThatThrownBy(() -> CallGraphKey.requireCurrent(directory, key(withAnalysis(this.base, same)), COMMAND))
                .hasMessageContaining("(taie g:b:1/second.jar, taie second.jar changed)");
    }

    private static CallGraphKey.Library jar(final String coordinate, final Path file) {
        return new CallGraphKey.Library(coordinate, file);
    }

    /** Writes the current key as a cached graph, applies the change, and expects exactly the component to be stale. */
    private void changes(final String component, final Change change) throws IOException {
        final Path directory = this.root.resolve("graph");
        new CallGraphWriter().write(directory, key(this.base));
        assertThat(CallGraphKey.isCurrent(directory, key(this.base))).isTrue();
        assertThatCode(() -> CallGraphKey.requireCurrent(directory, key(this.base), COMMAND))
                .doesNotThrowAnyException();

        final CallGraphKey.Inputs changed = change.apply(this.base);
        final List<String> key = key(changed);

        assertThat(CallGraphKey.isCurrent(directory, key)).as(component).isFalse();
        assertThatThrownBy(() -> CallGraphKey.requireCurrent(directory, key, COMMAND))
                .as(component)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the call graph graph is not current (" + component + " changed); run: " + COMMAND);
        this.base = changed;
    }

    @Test
    void aTextSideClassChangesOnlyTheTextDigest() throws IOException {
        final String callgraph = "de/timscho/mccallgraphs/solve/";
        int constant = 10;
        for (final String writer : List.of(
                "SolvedGraphDump",
                "CallGraphWriter",
                "LibraryPassages",
                "LibraryDowncalls",
                "AbsentReceivers",
                "SyntheticSites",
                "BciIndex")) {
            final int own = constant++;
            this.changes("text-plugin", value -> this.classFile(value, callgraph + writer + ".class", own));
            final int nested = constant++;
            this.changes("text-plugin", value -> this.classFile(value, callgraph + writer + "$Run.class", nested));
        }
        this.changes("solve-plugin", value -> this.classFile(value, callgraph + "SolvedExport.class", 1));
        this.changes("solve-plugin", value -> this.classFile(value, callgraph + "x/SolvedGraphDump.class", 2));
        this.changes("solve-plugin", value -> this.classFile(value, callgraph + "SolvedGraphDumpX.class", 3));
        this.changes(
                "solve-plugin", value -> this.rewrite(value, value.plugin().resolve(callgraph + "BciIndex.txt"), "b"));
    }

    @Test
    void anEditThatLeavesTheBytecodeLeavesTheKey() throws IOException {
        final String path = "de/timscho/mccallgraphs/solve/V.class";
        this.classFile(this.base, path, 1);
        final List<String> before = key(this.base);

        Files.write(
                this.base.plugin().resolve(path),
                PluginFilesTest.classFile(new PluginFilesTest.Form("B.java", 99, "y", "q", 1, "(I)I", false, true)));
        assertThat(key(this.base))
                .as("another source name, line, local, parameter and member order")
                .isEqualTo(before);
    }

    /** Writes a file of the library data below the data directory. */
    private CallGraphKey.Inputs data(final CallGraphKey.Inputs value, final String path, final String text) {
        return this.rewrite(value, Objects.requireNonNull(value.libraryData()).resolve(path), text);
    }

    @Test
    void libraryDataCountsOnlyForTheJarsOfTheProgramAndTheJdk() throws IOException {
        this.changes("data lib.jar", value -> this.data(value, "lib.jar/gson.pins", "p/A 01\n"));
        this.changes("data lib.jar", value -> this.data(value, "lib.jar/gson.pins", "p/A 02\n"));
        this.changes("data lib.jar", value -> this.data(value, "lib.jar/more/mixer.pin", "03\n"));
        // A file of the same content under another name is another kind of data: the path counts.
        this.changes("data lib.jar", value -> {
            final Path directory = Objects.requireNonNull(value.libraryData()).resolve("lib.jar/more");
            Files.move(directory.resolve("mixer.pin"), directory.resolve("mixer-audited"));
            return value;
        });
        this.changes("data jdk", value -> this.data(value, "jdk/mixer-audited", "a#b#()V\tread\n"));
        final List<String> before = key(this.base);

        this.data(this.base, "lib-2.jar/gson.pins", "p/A 04\n");
        this.data(this.base, "client/gson.pins", "p/A 05\n");
        this.data(this.base, "reader.jar/gson.pins", "p/A 06\n");
        assertThat(key(this.base))
                .as("the data of a library jar the program lacks, of the client's name and of an analysis jar")
                .isEqualTo(before);
        assertThat(before).filteredOn(line -> line.startsWith("data ")).hasSize(2);

        final CallGraphKey.Inputs none = new CallGraphKey.Inputs(
                this.base.client(),
                this.base.release(),
                this.base.libraries(),
                this.base.jdkVersion(),
                this.base.jdkHome(),
                this.base.analysis(),
                this.base.plugin(),
                null,
                this.base.options(),
                this.base.main(),
                this.base.entries(),
                this.base.roots(),
                this.base.scopes());
        assertThat(key(none)).noneMatch(line -> line.startsWith("data "));
    }

    /** The path in the plugin's jar of a table read by hand. */
    private static String table(final String file) {
        return "de/timscho/mccallgraphs/solve/" + file;
    }

    /** A row of the offset table of a jar. */
    private static String offsetRow(final String jar, final String method, final char digit) {
        return jar + "\t" + method + "\t" + String.valueOf(digit).repeat(64) + "\tread by hand\n";
    }

    @Test
    void aTableRowChangesOnlyItsTableLineAndOnlyForTheJarsOfTheProgram() throws IOException {
        final String offsets = table("unsafe-offset-uses.tsv");
        final String own = offsetRow("lib.jar", "p/A#a()J", 'a');
        final String other = offsetRow("lib-2.jar", "p/A#a()J", 'b');
        this.changes(
                "table unsafe-offset-uses.tsv",
                value -> this.rewrite(value, value.plugin().resolve(offsets), "# the rows\n" + own));
        final List<String> before = key(this.base);

        this.rewrite(this.base, this.base.plugin().resolve(offsets), "# the rows, again\n\n" + own + other);
        assertThat(key(this.base))
                .as("a row of a jar the program lacks, a comment and a blank line")
                .isEqualTo(before);

        this.changes(
                "table unsafe-offset-uses.tsv",
                value -> this.rewrite(
                        value, value.plugin().resolve(offsets), offsetRow("lib.jar", "p/A#a()J", 'c') + other));
        this.changes(
                "table unsafe-offset-uses.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(offsets),
                        offsetRow("lib.jar", "p/A#a()J", 'c') + other + offsetRow("client@fixture", "p/C#c()J", 'd')));
        this.changes(
                "table foreign-uses.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(table("foreign-uses.tsv")),
                        "lookup\tlib.jar\tp/A#a()V\t" + "e".repeat(64) + "\tread by hand\n"));
        final List<String> foreign = key(this.base);
        this.rewrite(
                this.base,
                this.base.plugin().resolve(table("foreign-uses.tsv")),
                "lookup\tlib.jar\tp/A#a()V\t" + "e".repeat(64) + "\tread by hand\n" + "lookup\tlib-2.jar\tp/A#a()V\t"
                        + "f".repeat(64) + "\tread by hand\n");
        assertThat(key(this.base))
                .as("a foreign row of a jar the program lacks")
                .isEqualTo(foreign);
        this.changes(
                "table upcalls.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(table("upcalls.tsv")),
                        upcallHeader() + upcallRow("lib.jar", "p/A#r(Ljava/lang/Object;)V")));
    }

    /** The header line of the upcall table. */
    private static String upcallHeader() {
        return "jar\tregister\targument\tcallback\tat\tabout\n";
    }

    /** A row of the upcall table of a jar. */
    private static String upcallRow(final String jar, final String register) {
        return jar + "\t" + register + "\t0\tp/B#c()V\tnone\tread by hand\n";
    }

    /** A client row applies to its own release only; the JDK's rows apply to every release. */
    @Test
    void aClientRowCountsOnlyForItsReleaseAndAJdkRowForEvery() throws IOException {
        final String offsets = table("unsafe-offset-uses.tsv");
        this.rewrite(this.base, this.base.plugin().resolve(offsets), offsetRow("lib.jar", "p/A#a()J", 'a'));
        final List<String> before = key(this.base);

        this.rewrite(
                this.base,
                this.base.plugin().resolve(offsets),
                offsetRow("lib.jar", "p/A#a()J", 'a') + offsetRow("client@26.2", "p/C#c()J", 'b'));
        assertThat(key(this.base)).as("a row of another release's client").isEqualTo(before);

        this.changes(
                "table unsafe-offset-uses.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(offsets),
                        offsetRow("lib.jar", "p/A#a()J", 'a')
                                + offsetRow("client@26.2", "p/C#c()J", 'b')
                                + offsetRow("client@fixture", "p/C#c()J", 'c')));
        this.changes(
                "table unsafe-offset-uses.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(offsets),
                        offsetRow("lib.jar", "p/A#a()J", 'a')
                                + offsetRow("client@26.2", "p/C#c()J", 'b')
                                + offsetRow("jdk", "java/lang/A#a()J", 'd')));
    }

    /**
     * The upcall table's key line covers its rows of the program's jars and the registering method of every row, as its
     * reader refuses a program that declares a registering method only other jars' rows name.
     */
    @Test
    void anUpcallRowOfAnotherJarCountsOnlyByItsRegisteringMethod() throws IOException {
        final String upcalls = table("upcalls.tsv");
        final String register = "p/A#r(Ljava/lang/Object;)V";
        this.rewrite(this.base, this.base.plugin().resolve(upcalls), upcallHeader() + upcallRow("lib.jar", register));
        final List<String> before = key(this.base);

        this.rewrite(
                this.base,
                this.base.plugin().resolve(upcalls),
                upcallHeader()
                        + upcallRow("lib.jar", register)
                        + upcallRow("lib-2.jar", register)
                        + upcallRow("client@26.2", register));
        assertThat(key(this.base))
                .as("rows of other jars of a registering method a row of the program's jars names")
                .isEqualTo(before);

        this.changes(
                "table upcalls.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(upcalls),
                        upcallHeader()
                                + upcallRow("lib.jar", register)
                                + upcallRow("lib-2.jar", "p/A#s(Ljava/lang/Object;)V")));
        this.changes(
                "table upcalls.tsv",
                value -> this.rewrite(
                        value,
                        value.plugin().resolve(upcalls),
                        upcallHeader() + upcallRow("lib.jar", register) + upcallRow("jdk", register)));
    }

    @Test
    void aTableKeyLineCoversTheRowsTheReaderTakes() throws IOException, NoSuchAlgorithmException {
        final List<String> rows = List.of(
                offsetRow("lib.jar", "p/A#a()J", 'a').strip(),
                offsetRow("lib-2.jar", "p/A#a()J", 'b').strip(),
                offsetRow("client@fixture", "p/C#c()J", 'c').strip());
        this.rewrite(
                this.base, this.base.plugin().resolve(table("unsafe-offset-uses.tsv")), String.join("\n", rows) + "\n");
        final List<String> read = UnsafeOffsetUses.applying(
                rows,
                this.base.libraries().stream().map(CallGraphKey.Library::jar).toList());

        assertThat(read).containsExactly(rows.get(0), rows.get(2));
        assertThat(key(this.base))
                .contains("table unsafe-offset-uses.tsv "
                        + CallGraphText.hex(MessageDigest.getInstance("SHA-256")
                                .digest(CallGraphText.lines(read).getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void aMissingGraphIsNotCurrent() throws IOException {
        final List<String> key = key(this.base);

        assertThat(CallGraphKey.isCurrent(this.root.resolve("none"), key)).isFalse();
        assertThatThrownBy(() -> CallGraphKey.requireCurrent(this.root.resolve("none"), key, COMMAND))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("no call graph none is cached; run: " + COMMAND);
    }

    @Test
    void aKeyFromAnotherFormatIsStale() throws IOException {
        final Path directory = this.root.resolve("graph");
        final List<String> key = key(this.base);
        new CallGraphWriter()
                .write(
                        directory,
                        key.stream()
                                .map(line -> ("format " + CallGraphWriter.FORMAT).equals(line) ? "format 0" : line)
                                .toList());

        assertThatThrownBy(() -> CallGraphKey.requireCurrent(directory, key, COMMAND))
                .hasMessage("the call graph graph is not current (format changed); run: " + COMMAND);
    }

    /** Rewrites an input file in place and returns the unchanged inputs. */
    private CallGraphKey.Inputs rewrite(final CallGraphKey.Inputs value, final Path file, final String text) {
        try {
            Files.createDirectories(Objects.requireNonNull(file.getParent()));
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
        return value;
    }

    @Test
    void placeholderOptionsGiveTheSameKeyInAnotherTree() throws IOException {
        final String options = "b:2;gson-entry-jars:{client}|{lib:g:lib};a:1";
        final CallGraphKey.Inputs here = withOptions(this.base, options);
        final CallGraphKey.Inputs there = new CallGraphKey.Inputs(
                this.file("other/tree/client.jar", "client"),
                "fixture",
                List.of(new CallGraphKey.Library("g:lib:1", this.file("other/cache/lib.jar", "lib"))),
                here.jdkVersion(),
                directory(this.file("other/jdk/lib/modules", "modules"), 2),
                List.of(
                        new CallGraphKey.Library("g:analysis:1", this.file("other/a/analysis.jar", "analysis")),
                        new CallGraphKey.Library("g:reader:1", this.file("other/a/reader.jar", "reader"))),
                directory(this.file("other/tree/sources/p/A.java", "class A {}"), 2),
                this.root.resolve("other/tree/libraries"),
                options,
                here.main(),
                here.entries(),
                here.roots(),
                here.scopes());

        assertThat(key(there)).isEqualTo(key(here));
        assertThat(String.join("\n", key(here)))
                .as("the key names the jar by its placeholder, never by a path")
                .contains("gson-entry-jars:{client}|{lib:g:lib}")
                .doesNotContain(this.root.toString())
                .doesNotContain(this.root.toString().replace('\\', '/'));
    }

    @Test
    void anOptionThatNamesAPathIsRefused() {
        for (final String path : List.of("C:" + "/some/client.jar", "C:" + "\\some\\client.jar", "/some/client.jar")) {
            assertThatThrownBy(() -> key(withOptions(this.base, "a:1;gson-entry-jars:{client}|" + path)))
                    .as(path)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("gson-entry-jars")
                    .hasMessageContaining("{client}");
        }
    }

    private static CallGraphKey.Inputs withOptions(final CallGraphKey.Inputs value, final String options) {
        return new CallGraphKey.Inputs(
                value.client(),
                value.release(),
                value.libraries(),
                value.jdkVersion(),
                value.jdkHome(),
                value.analysis(),
                value.plugin(),
                value.libraryData(),
                options,
                value.main(),
                value.entries(),
                value.roots(),
                value.scopes());
    }

    /** A change of the inputs, in place on disk or as new inputs. */
    private interface Change {
        CallGraphKey.Inputs apply(CallGraphKey.Inputs value) throws IOException;
    }
}
