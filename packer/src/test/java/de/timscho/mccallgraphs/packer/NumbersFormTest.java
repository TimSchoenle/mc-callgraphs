package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import de.timscho.mccallgraphs.checks.LeakCheck;
import de.timscho.mccallgraphs.checks.OwnWords;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NumbersFormTest {
    private static final String RUN = "0f".repeat(32);
    private static final String HARD = "say \"no\" \\ or\nbreak | tab\t, ProxyObj and premise " + (char) 0xa7;
    /** Words of the rows that stand in the texts of the Java runtime, which the small jar has to replace. */
    private static final String JAVA_WORDS =
            "raw starts classes calls constant end options server getter Proxy M i x a text variables heap sets flows";

    private static final String MARKS = "(" + (char) 1 + "[0-9]+[a-z]|[^A-Za-z0-9])+";
    private static final String METHOD = "game/Secret$Thing#tick(ILjava/lang/String;)V";
    /** A method that only the solver made: the class has none with these parameters. */
    private static final String SOLVERS_METHOD = "game/Secret$Thing#tick()V";

    @TempDir
    private Path folder;

    private Path stored;
    private Path jar;
    private Path work;
    private JarNames names;
    private PinnedFiles files;
    private FrontEnd frontEnd;
    private BodyStep bodies;

    @BeforeEach
    void makeASmallGraph() throws IOException, PackException {
        this.work = Files.createDirectory(this.folder.resolve("work"));
        this.jar = this.folder.resolve("game.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(this.jar))) {
            out.putNextEntry(new ZipEntry("game/Secret$Thing.class"));
            out.write(type());
            out.closeEntry();
        }
        this.names = JarNames.read(this.jar);
        final Path reader = Path.of("lib", "jrt-fs.jar");
        Files.createDirectory(this.folder.resolve("lib"));
        Files.copy(Path.of(System.getProperty("java.home")).resolve(reader), this.folder.resolve(reader));
        this.files = new PinnedFiles(this.jar, List.of(), this.folder);
        this.frontEnd = new FrontEnd(
                Path.of(System.getProperty("java.home"), "bin", "java"),
                Stream.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator, -1))
                        .map(Path::of)
                        .toList(),
                64);
        this.bodies = new BodyStep(this.files, this.frontEnd, this.work);
        this.stored = Files.createDirectory(this.folder.resolve("stored"));
        this.graph("1\tLgame/Secret$Thing; ReflectiveObj 0f0f0f0f0f0f0f0f");
    }

    @Test
    void writesNumbersAloneAndMakesTheSameFilesAgain() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);

        final Path report = this.folder.resolve("report.tsv");
        assertThat(LeakCheck.isClean(published, List.of(this.jar), List.of(), report))
                .isTrue();
        assertThat(LeakCheck.covers(report, published)).isTrue();

        final Path again = this.folder.resolve("again");
        NumbersForm.rebuild(published, this.names, this.bodies, again, this.work);
        this.requireSameContent(again);
        assertThat(GraphCache.isWhole(again)).isTrue();
    }

    /** The reader asks for each file by the name the list has, which ends with .gz, and knows no other form. */
    @Test
    void theCacheHoldsTheFilesUnderTheNamesTheReaderAsksFor() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        final Path graph = new GraphCache(this.folder.resolve("cache"))
                .graph(published, (packed, mine) -> this.rebuildInto(published, packed, mine));

        final List<String> rows = Files.readAllLines(graph.resolve("facts.txt"));
        assertThat(rows.getFirst()).isEqualTo("# raw 3 facts " + RUN);
        final List<String> listed = rows.stream()
                .filter(row -> !row.startsWith("#") && !row.contains("\tleft out\t"))
                .map(row -> row.split("\t", 2)[0])
                .toList();
        assertThat(listed).contains("calls.bin.gz", "code.txt.gz", "classes.txt.gz", "heap.bin.gz", "key.txt");
        try (Stream<Path> all = Files.list(graph)) {
            assertThat(all.map(one -> String.valueOf(one.getFileName())).filter(name -> !name.equals("facts.txt")))
                    .containsExactlyInAnyOrderElementsOf(listed);
        }
        final StoredFolder solved = new StoredFolder(this.stored);
        for (final String name : listed) {
            final boolean isKey = name.equals("key.txt");
            assertThat(name.endsWith(".gz")).as(name).isNotEqualTo(isKey);
            if (!isKey) {
                try (InputStream wanted = solved.open(name.substring(0, name.length() - ".gz".length()));
                        InputStream made = new GZIPInputStream(Files.newInputStream(graph.resolve(name)))) {
                    assertThat(made.readAllBytes()).as(name).isEqualTo(wanted.readAllBytes());
                }
            }
        }
    }

    private void rebuildInto(final Path published, final Path packed, final Path mine) throws PackException {
        try {
            NumbersForm.rebuild(published, this.names, new BodyStep(this.files, this.frontEnd, mine), packed, mine);
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "test", e);
        }
    }

    @Test
    void writesTheFlowsOfAGraphAndMakesThemAgain() throws IOException, PackException {
        final Path flows = Files.createDirectory(this.folder.resolve("flows"));
        final StoredFolder solve = new StoredFolder(flows);
        text(solve, "flows.txt", "# raw 3 flows " + RUN + "\n" + METHOD + " 0123456789abcdef\n# end 1\n");
        text(solve, "flows-2.txt", "# raw 3 flows-2 " + RUN + "\nv12 a1b2c3d4\n# end 1\n");
        final Path published = this.folder.resolve("published");
        NumbersForm.writeFlows(flows, this.stored, this.names, OwnWords.read(), published, "-1", this.work);

        final Path report = this.folder.resolve("report.tsv");
        assertThat(LeakCheck.isClean(published, List.of(this.jar), List.of(), report))
                .isTrue();
        final Path again = this.folder.resolve("again");
        NumbersForm.rebuildFlows(published, this.stored, this.names, again, this.work);
        for (final String name : List.of("flows.txt", "flows-2.txt")) {
            try (InputStream wanted = solve.open(name);
                    InputStream made = new StoredFolder(again).open(name)) {
                assertThat(made.readAllBytes()).as(name).isEqualTo(wanted.readAllBytes());
            }
        }
        assertThat(again.resolve("flows.txt.gz")).exists();
        assertThat(GraphCache.isWhole(again)).isTrue();
    }

    @Test
    void refusesFlowsOfAnotherRun() throws IOException, PackException {
        final Path flows = Files.createDirectory(this.folder.resolve("flows"));
        final Path published = this.folder.resolve("published");
        text(new StoredFolder(flows), "flows.txt", "# raw 3 flows " + "1f".repeat(32) + "\n# end 0\n");
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> NumbersForm.writeFlows(
                        flows, this.stored, this.names, OwnWords.read(), published, "-1", this.work))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.CONTENT_DIFFERS));
        this.requireNoFolder("published");

        text(new StoredFolder(flows), "flows.txt", "# raw 3 flows " + RUN + "\n# end 0\n");
        NumbersForm.writeFlows(flows, this.stored, this.names, OwnWords.read(), published, "-1", this.work);
        this.text("starts.txt", "# raw 3 starts " + "1f".repeat(32) + "\n# end 0\n");
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> NumbersForm.rebuildFlows(
                        published, this.stored, this.names, this.folder.resolve("again"), this.work))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.CONTENT_DIFFERS));
        this.requireNoFolder("again");
    }

    @Test
    void refusesAGraphWithAFileInBothForms() throws IOException {
        final Path list = this.stored.resolve("facts.txt");
        Files.writeString(list, Files.readString(list).replace("# end ", "calls.bin\t1\t" + RUN + "\n# end "));
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> this.write(this.folder.resolve("published")))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.UNKNOWN_FORM));
    }

    private void requireSameContent(final Path again) throws IOException, PackException {
        final StoredFolder one = new StoredFolder(this.stored);
        final StoredFolder other = new StoredFolder(again);
        assertThat(other.listed()).isEqualTo(one.listed());
        for (final String name : one.listed().files()) {
            try (InputStream wanted = one.open(name);
                    InputStream made = other.open(name)) {
                assertThat(made.readAllBytes()).as(name).isEqualTo(wanted.readAllBytes());
            }
        }
    }

    @Test
    void writesNoFolderIfAWordHasNoNumber() throws IOException {
        this.graph("1\tUnheardOf");
        final Path published = this.folder.resolve("published");
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> this.write(published))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.TEXT_LEFT_OVER))
                .withMessageNotContaining("UnheardOf");
        assertThat(this.work.resolve("leftovers.tsv")).hasContent("1\tUnheardOf");
        this.requireNoFolder("published");
    }

    /** The stand-in for the front end gives every body as rest, as the real one would do with one it can't make. */
    @Test
    void writesNoFolderIfTheRestHoldsABodyOfAPinnedFile() throws IOException {
        this.text("code.txt", "M " + SOLVERS_METHOD + " i-\n1 x\nM " + METHOD + " i-\n1 x\n");
        final Path published = this.folder.resolve("published");
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> this.write(published))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.PINNED_BODY))
                .withMessageContaining("1 of 2")
                .withMessageNotContaining("Secret");
        this.requireNoFolder("published");
    }

    @Test
    void takesOurPackageOnlyAsAWhole() throws IOException {
        for (final String other : List.of("other.RawFacts2", "mccallgraphsx.RawFacts2")) {
            this.graph(OwnWords.PACKAGE.replace("mccallgraphs", other));
            assertThatExceptionOfType(PackException.class)
                    .as(other)
                    .isThrownBy(() -> this.write(this.folder.resolve("published")))
                    .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.TEXT_LEFT_OVER));
        }
    }

    /** That the way back gives the same file is no proof: a text taken for numbers comes back the same too. */
    @Test
    void writesMarksWhereTheNamesStoodInAFileOfNumbers() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);

        final String calls = content(published, "calls.bin");
        assertThat(calls).startsWith("# " + (char) 1);
        final InputStream in = afterFirstRow(calls);
        assertThat(NumberForm.PUBLISHED.read(in)).isEqualTo(300);
        assertThat(NumberForm.PUBLISHED.read(in)).isEqualTo(1);
        assertThat(textIn(in)).isEqualTo("ReflectiveObj");
        assertThat(NumberForm.PUBLISHED.read(in)).isEqualTo(1);
        assertThat(textIn(in)).matches(MARKS);
        for (final long number : new long[] {1, 7, 1, 2, 2, 0}) {
            assertThat(NumberForm.PUBLISHED.read(in)).isEqualTo(number);
        }
        assertThat(textIn(in)).matches(MARKS);

        final InputStream variables = afterFirstRow(content(published, "variables.bin"));
        assertThat(NumberForm.PUBLISHED.read(variables)).isEqualTo(1);
        assertThat(textIn(variables)).matches(MARKS);
    }

    @Test
    void writesEveryOtherNumberOfTheFourFilesAsItIs() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        final StoredFolder graph = new StoredFolder(this.stored);
        for (final String name : List.of("calls.bin", "variables.bin", "heap.bin", "sets.bin")) {
            try (InputStream one = graph.open(name);
                    InputStream other = Unpacker.open(new PublishedFolder(published).path(name))) {
                assertThat(SideBySide.texts(name, one, other))
                        .as(name)
                        .hasSize(
                                switch (name) {
                                    case "calls.bin" -> 5;
                                    case "variables.bin" -> 3;
                                    default -> 1;
                                })
                        .allMatch(text -> text.equals("ReflectiveObj")
                                || !text.replaceAll((char) 1 + "[0-9]+[a-z]", "")
                                        .matches("(?s).*[A-Za-z].*"));
            }
        }
    }

    @Test
    void writesNoFolderIfAWordInAFileOfNumbersHasNoNumber() throws IOException {
        final Path published = this.folder.resolve("published");
        for (final String name : List.of("calls.bin", "variables.bin")) {
            this.graph("1");
            this.binary(name, name.equals("calls.bin") ? calls("UnheardOf") : variables("UnheardOf"));
            assertThatExceptionOfType(PackException.class)
                    .as(name)
                    .isThrownBy(() -> this.write(published))
                    .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.TEXT_LEFT_OVER));
            assertThat(this.work.resolve("leftovers.tsv")).hasContent("1\tUnheardOf");
            this.requireNoFolder("published");
        }
    }

    @Test
    void refusesAFileOfNumbersOfNoKnownKind() {
        for (final String name : List.of("calls", "others.bin")) {
            assertThatExceptionOfType(PackException.class)
                    .as(name)
                    .isThrownBy(() -> new NumberFile(
                                    new ByteArrayInputStream(new byte[] {10}),
                                    OutputStream.nullOutputStream(),
                                    NumberForm.STORED,
                                    NumberForm.PUBLISHED,
                                    row -> row)
                            .copy(name))
                    .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.UNKNOWN_FORM));
        }
    }

    @Test
    void writesNoFolderIfARebuiltFileIsAnotherOne() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        try (OutputStream out = Xz.pack(published.resolve("classes.txt.xz"), "-1")) {
            out.write("# raw 3 classes\n".getBytes(StandardCharsets.US_ASCII));
        }
        this.requireRefused(published, PackException.Code.CONTENT_DIFFERS);
    }

    /** The file must not be written to its end first: it could be as long as somebody likes. */
    @Test
    void stopsAtAFileLongerThanTheListSays() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        final Path contents = published.resolve("contents.tsv");
        Files.writeString(contents, Files.readString(contents).replaceFirst("classes\\.txt\t[0-9]+", "classes.txt\t9"));
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> NumbersForm.rebuild(
                        published, this.names, this.bodies, this.folder.resolve("again"), this.work))
                .withMessageContaining("longer than the published one")
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.CONTENT_DIFFERS));
        this.requireNoFolder("again");
    }

    /** Nothing leaves before a row ends, so the size of what is made does not stop these. Each is small when packed. */
    @Test
    void stopsAtOneHugeRow() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        for (final String name : new String[] {"classes.txt.xz", "calls.bin.xz", "settings.txt.xz", "rest.txt.xz"}) {
            final Path file = published.resolve(name);
            final byte[] kept = Files.readAllBytes(file);
            try (OutputStream out = Xz.pack(file, "-1")) {
                final byte[] part = new byte[1 << 20];
                Arrays.fill(part, (byte) '-');
                for (int i = 0; i < 40; i++) {
                    out.write(part);
                }
            }
            assertThat(Files.size(file)).as(name).isLessThan(1 << 16);
            assertThatExceptionOfType(PackException.class)
                    .isThrownBy(() -> NumbersForm.rebuild(
                            published, this.names, this.bodies, this.folder.resolve("again"), this.work))
                    .as(name)
                    .withMessageContaining("longer than the published one")
                    .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.CONTENT_DIFFERS));
            this.requireNoFolder("again");
            Files.write(file, kept);
        }
    }

    /** Each row is a short one, but every mark of three bytes stands for a name of forty. */
    @Test
    void stopsAtARowOfManyMarks() throws IOException, PackException {
        final String marks = ((char) 1 + "0m").repeat(Limit.ROW / 30);
        final ByteArrayOutputStream calls = new ByteArrayOutputStream();
        calls.write("calls\n".getBytes(StandardCharsets.ISO_8859_1));
        for (final long number : new long[] {1, 1, marks.length()}) {
            NumberForm.PUBLISHED.write(number, calls);
        }
        calls.write(marks.getBytes(StandardCharsets.ISO_8859_1));
        final Map<String, byte[]> planted = Map.of(
                "classes.txt", ("a\n" + marks).getBytes(StandardCharsets.ISO_8859_1),
                "sets.bin", (marks + "\n").getBytes(StandardCharsets.ISO_8859_1),
                "calls.bin", calls.toByteArray());
        final RowNames reader = new RowNames(this.names, new Digests(List.of()));
        for (final Map.Entry<String, byte[]> file : planted.entrySet()) {
            assertThatExceptionOfType(PackException.class)
                    .isThrownBy(() -> NumbersForm.copy(
                            file.getKey(),
                            new ByteArrayInputStream(file.getValue()),
                            OutputStream.nullOutputStream(),
                            NumberForm.PUBLISHED,
                            NumberForm.STORED,
                            reader::read))
                    .as(file.getKey())
                    .withMessageContaining("longer than any")
                    .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.CONTENT_DIFFERS));
        }
    }

    /** The front end would run its code. */
    @Test
    void refusesAReaderOfTheRuntimeThatIsNotItsOwn() throws IOException {
        final Path reader = this.folder.resolve("lib").resolve("jrt-fs.jar");
        final byte[] changed = Files.readAllBytes(reader);
        changed[changed.length / 2] ^= 1;
        Files.write(reader, changed);
        this.requireWrongReader();
        Files.delete(reader);
        this.requireWrongReader();
    }

    private void requireWrongReader() {
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> this.bodies.writeRest(this.stored, this.work.resolve("rest.txt")))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.WRONG_PIN));
        assertThat(this.work.resolve("front-end-rest.log")).doesNotExist();
    }

    /** A Linux without a language has no such names. On GitHub every system has them, so nothing is left out there. */
    private Path withALetterOutsideEnglish() {
        try {
            return this.folder.resolve("gr" + (char) 0xfc + "n");
        } catch (final InvalidPathException e) {
            assertThat(System.getenv("GITHUB_ACTIONS"))
                    .as("this test must not be left out on GitHub: " + e.getReason())
                    .isNull();
            return Assumptions.abort("without a language, such as LC_ALL=C.UTF-8, this system has no name with such a"
                    + " letter: " + e.getReason());
        }
    }

    /** On Windows java reads its file of options in another encoding than the one Java writes by default. */
    @Test
    void findsASolverInAFolderWithALetterOutsideEnglish() throws IOException, PackException {
        final Path solver = Files.createDirectory(this.withALetterOutsideEnglish());
        final Path type = solver.resolve("de/timscho/mccallgraphs/solve/BodyFiles.class");
        Files.createDirectories(type.getParent());
        try (InputStream in =
                NumbersFormTest.class.getResourceAsStream("/de/timscho/mccallgraphs/solve/BodyFiles.class")) {
            Files.write(type, in.readAllBytes());
        }
        final FrontEnd there = new FrontEnd(this.frontEnd.java(), List.of(solver), 64);

        new BodyStep(this.files, there, this.work).writeRest(this.stored, this.work.resolve("rest.txt"));

        assertThat(this.work.resolve("rest.txt")).content().startsWith("M " + SOLVERS_METHOD);
    }

    @Test
    void refusesANumberThatPointsToNothing() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        for (final String row :
                List.of((char) 1 + "99999999c", (char) 1 + "99999999999c", (char) 1 + "c", "" + (char) 1)) {
            try (OutputStream out = Xz.pack(published.resolve("classes.txt.xz"), "-1")) {
                out.write(row.getBytes(StandardCharsets.US_ASCII));
            }
            this.requireRefused(published, PackException.Code.BAD_NUMBER);
        }
    }

    @Test
    void refusesAnotherFormatAndADamagedFile() throws IOException, PackException {
        final Path published = this.folder.resolve("published");
        this.write(published);
        final Path packed = published.resolve("classes.txt.xz");
        final byte[] whole = Files.readAllBytes(packed);
        Files.write(packed, java.util.Arrays.copyOf(whole, whole.length - 8));
        assertThatExceptionOfType(IOException.class)
                .isThrownBy(() -> NumbersForm.rebuild(
                        published, this.names, this.bodies, this.folder.resolve("again"), this.work));
        this.requireNoFolder("again");

        final Path contents = published.resolve("contents.tsv");
        Files.writeString(contents, Files.readString(contents).replaceFirst("format\t1", "format\t2"));
        this.requireRefused(published, PackException.Code.UNKNOWN_FORM);
    }

    @Test
    void leavesAFolderThatIsThereAlone() throws IOException {
        final Path there = Files.createDirectory(this.folder.resolve("published"));
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> this.write(there))
                .satisfies(e -> assertThat(e.code()).isEqualTo(PackException.Code.TARGET_EXISTS));
        assertThat(there).isEmptyDirectory();
    }

    private void write(final Path published) throws IOException, PackException {
        NumbersForm.write(this.stored, this.names, OwnWords.read(), this.bodies, published, "-1", this.work);
    }

    private void requireRefused(final Path published, final PackException.Code code) throws IOException {
        assertThatExceptionOfType(PackException.class)
                .isThrownBy(() -> NumbersForm.rebuild(
                        published, this.names, this.bodies, this.folder.resolve("again"), this.work))
                .satisfies(e -> assertThat(e.code()).isEqualTo(code));
        this.requireNoFolder("again");
    }

    /** Neither the folder nor a half one beside it. */
    private void requireNoFolder(final String name) throws IOException {
        try (Stream<Path> all = Files.list(this.folder)) {
            assertThat(all.map(one -> String.valueOf(one.getFileName()))).noneMatch(one -> one.startsWith(name));
        }
    }

    /** One row of each kind the writers of a graph have; the classes end with the given one. */
    private void graph(final String last) throws IOException {
        final StoredFolder graph = new StoredFolder(this.stored);
        this.text("starts.txt", "# raw 3 starts " + RUN + "\n" + METHOD + "\n# end 1\n");
        this.text(
                "classes.txt",
                "# raw 3 classes " + RUN + "\ngame/Secret$Thing\tgame.Secret$Thing v1 %ci0 %ci-1 %c7 5D\n"
                        + "<game.Secret$Thing: void tick(int,java.lang.String)>\t<game.Secret$Thing: int[] level>\n"
                        + "game/Secret$Thing#level:[I\tProxy$game_002eSecret_0024Thing_002c\n"
                        + "constant java.lang.String \"" + TextForm.LITERAL.written(Latin.of(HARD)) + "\"\n"
                        + "a:" + OwnWords.PACKAGE + ".RawFacts2," + OwnWords.PACKAGE + ".solve.RawFacts2\n"
                        + "AnnotationValuesObj (text=\"" + TextForm.VALUE.written(Latin.of(HARD)) + "\")\n" + last
                        + "\n");
        this.text("code.txt", "M " + SOLVERS_METHOD + " i-\n1 \"" + TextForm.BODY.written(Latin.of(HARD)) + "\" x\n");
        this.binary("calls.bin", calls(METHOD));
        this.binary("variables.bin", variables(METHOD));
        // one field of an object, one static field, no array; then a set of three objects and an empty one
        this.binary("heap.bin", numbers("heap", 1, 97, 300, 0, 1, 5, 1, 0));
        this.binary("sets.bin", numbers("sets", 3, 110, 97, 109, 0));
        graph.writeKey(List.of("client " + RUN, "options a:1-Secret", "client-java " + RUN, "server-getter " + METHOD));
        graph.writeList(
                List.of(
                        "calls.bin",
                        "classes.txt",
                        "code.txt",
                        "heap.bin",
                        "key.txt",
                        "sets.bin",
                        "starts.txt",
                        "variables.bin"),
                List.of("flows.txt.gz\tleft out\t5\t" + RUN + "\t1"));
    }

    private void text(final String name, final String content) throws IOException {
        text(new StoredFolder(this.stored), name, content);
    }

    private static void text(final StoredFolder folder, final String name, final String content) throws IOException {
        try (OutputStream out = folder.create(name)) {
            out.write(content.getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    private void binary(final String name, final byte[] content) throws IOException {
        try (OutputStream out = new StoredFolder(this.stored).create(name)) {
            out.write(content);
        }
    }

    private static String content(final Path published, final String name) throws IOException {
        try (InputStream in = Unpacker.open(new PublishedFolder(published).path(name))) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static InputStream afterFirstRow(final String content) {
        return new ByteArrayInputStream(
                content.substring(content.indexOf('\n') + 1).getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String textIn(final InputStream in) throws IOException {
        return new String(in.readNBytes((int) NumberForm.PUBLISHED.read(in)), StandardCharsets.ISO_8859_1);
    }

    private static byte[] numbers(final String kind, final long... numbers) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("# raw 3 " + kind + " " + RUN + "\n").getBytes(StandardCharsets.US_ASCII));
        for (final long number : numbers) {
            NumberForm.STORED.write(number, out);
        }
        out.write("# end 1\n".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    /** A file of variables: one method with one variable and one pair. */
    private static byte[] variables(final String method) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("# raw 3 variables " + RUN + "\n").getBytes(StandardCharsets.US_ASCII));
        NumberForm.STORED.write(1, out);
        sized(method, out);
        for (final long number : new long[] {1, 4, 1, 12, 99}) {
            NumberForm.STORED.write(number, out);
        }
        out.write("# end 1\n".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    /** A file of calls with a target by name, a set spelled out, and the same set again. */
    private static byte[] calls(final String listed) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("# raw 3 calls " + RUN + "\n").getBytes(StandardCharsets.US_ASCII));
        NumberForm.STORED.write(300, out);
        for (final String text : List.of("ReflectiveObj", listed)) {
            NumberForm.STORED.write(1, out);
            sized(text, out);
        }
        // one method with one place and two targets: the first by name with a set of one group, the second by number
        for (final long number : new long[] {1, 7, 1, 2, 2, 0}) {
            NumberForm.STORED.write(number, out);
        }
        sized("game/Secret$Thing", out);
        for (final long number : new long[] {0, 1, 70_000, 65, 97, 5, 0}) {
            NumberForm.STORED.write(number, out);
        }
        out.write("# end 1\n".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static void sized(final String text, final ByteArrayOutputStream out) throws IOException {
        NumberForm.STORED.write(text.length(), out);
        out.write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static byte[] type() {
        return ClassFile.of()
                .build(
                        ClassDesc.ofInternalName("game/Secret$Thing"),
                        type -> type.withField("level", ConstantDescs.CD_int.arrayType(), ClassFile.ACC_PUBLIC)
                                .withMethodBody(
                                        "tick",
                                        MethodTypeDesc.of(
                                                ConstantDescs.CD_void, ConstantDescs.CD_int, ConstantDescs.CD_String),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.loadConstant(HARD)
                                                .pop()
                                                .loadConstant(JAVA_WORDS)
                                                .pop()
                                                .return_()));
    }
}
