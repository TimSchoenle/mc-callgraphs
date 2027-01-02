package de.timscho.mccallgraphs.checks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LeakCheckTest {
    private static final String MARK = Character.toString(1);

    /** A row as the writer of the numbers makes it: three marks, a word of our own, a form with a number, a number. */
    private static final String CLEAN =
            MARK + "44h" + MARK + "12c\t" + MARK + "3l" + MARK + "4c; ReflectiveObj v12 %ci0 %ci-1 %c7 77\n"
                    + OwnWords.PACKAGE + ".ReflectiveObj," + OwnWords.PACKAGE + "." + MARK + "5u.ReflectiveObj\n";

    private static final String FIRST_ROW = MARK + "1u 3 " + MARK + "2u\n";

    private static final String LAST_ROW = "# " + MARK + "3u 5\n";

    private static final String DIGEST = "0123456789abcdef".repeat(4);

    @TempDir
    private Path folder;

    private Path published;
    private Path jar;
    private Path names;
    private Path report;

    /** The check in a process of its own, for {@link #takesNoOptionsOfXzFromOutside}. */
    static void main(final String[] arguments) throws IOException {
        LeakCheck.isClean(
                Path.of(arguments[0]),
                List.of(Path.of(arguments[1])),
                List.of(Path.of(arguments[2])),
                Path.of(arguments[3]));
    }

    @BeforeEach
    void makeACleanFolder() throws IOException {
        this.published = Files.createDirectory(this.folder.resolve("published"));
        this.report = this.folder.resolve("report.tsv");
        this.names = Files.writeString(
                this.folder.resolve("inputs-of-the-repository.tsv"),
                "library\thttps://repo.example.org/maven2/org/some/thing/1.0/thing-1.0-natives.jar\t5\n");
        this.jar = this.folder.resolve("game.jar");
        // one class for a later Java than the one that runs, and a text that is also a word of our own
        jar(
                this.jar,
                type("secret/GameThing", 69),
                type("secret/premise", 90),
                type("secret/nnnnnnnn", 69),
                type("ABCDEFGHI", 69));
        this.packed("classes.txt.xz", CLEAN);
        this.packed("calls.bin.xz", calls(MARK + "3c", MARK + "4m"));
        this.packed("variables.bin.xz", variables(MARK + "4m"));
        this.packed(
                "sets.bin.xz",
                FIRST_ROW
                        + numbers(
                                70_000, 65, 66, 67, 68, 69, 70, 71, 72, 73, 5, 110, 110, 110, 110, 110, 110, 110, 110,
                                5));
        Files.writeString(this.published.resolve("digests.txt"), DIGEST + "\n");
        Files.writeString(
                this.published.resolve("inputs.tsv"),
                "client " + DIGEST + "\nlib org.some:thing:1.0:natives/thing-1.0-natives.jar " + DIGEST + "\n");
        Files.writeString(
                this.published.resolve("contents.tsv"),
                "format\t1\nclasses.txt\t12\t" + DIGEST + "\nflows.txt.gz\tleft out\t9\t" + DIGEST + "\t7\n");
    }

    @Test
    void isGreenForNumbersAloneAndCoversExactlyTheseBytes() throws IOException {
        assertThat(this.isClean()).isTrue();
        assertThat(LeakCheck.covers(this.report, this.published)).isTrue();
        assertThat(Files.readString(this.report))
                .contains("# own word\tReflectiveObj\t3", "# own word\t" + OwnWords.PACKAGE + "\t2");

        final Path file = this.published.resolve("classes.txt.xz");
        final byte[] data = Files.readAllBytes(file);
        data[data.length / 2] ^= 1;
        Files.write(file, data);
        assertThat(LeakCheck.covers(this.report, this.published)).isFalse();
    }

    @Test
    void coversNoFolderWithAFileMoreOrLess() throws IOException {
        assertThat(this.isClean()).isTrue();
        Files.createDirectory(this.published.resolve("more"));
        assertThat(LeakCheck.covers(this.report, this.published)).isFalse();
        Files.delete(this.published.resolve("more"));
        assertThat(LeakCheck.covers(this.report, this.published)).isTrue();
        Files.delete(this.published.resolve("digests.txt"));
        assertThat(LeakCheck.covers(this.report, this.published)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(
            quoteCharacter = '`',
            value = {
                "GameThing, GameThing",
                "tickTheGame, tickTheGame",
                "Proxy$secret_002eGameThing, 002eGameThing",
                "premise, premise",
                "Starting\\_Game, Starting",
                "x" + (char) 0xa7 + ", a byte",
                "\", a quote",
                "7 " + (char) 1 + "7cGameThing, GameThing",
                "7 " + (char) 1 + "c, a mark",
                "7 " + (char) 1 + "71h" + (char) 1 + "97h, a letter or digit as",
                "7 " + (char) 1 + "048h, a letter or digit as",
            })
    void isRedForAnythingThatIsNoNumberAndNoWordOfOurOwn(final String planted, final String refused)
            throws IOException {
        this.packed("classes.txt.xz", CLEAN + planted + "\n");

        assertThat(this.isClean()).isFalse();
        assertThat(LeakCheck.covers(this.report, this.published)).isFalse();
        assertThat(Files.readString(this.folder.resolve("report.tsv.private.tsv")))
                .contains(refused);
        assertThat(Files.readString(this.report)).doesNotContain("GameThing", "tickTheGame", "Starting");
    }

    @Test
    void keepsNoRefusedWordUnlessAskedAndDeletesTheOnesOfAnEarlierCheck() throws IOException {
        this.packed("classes.txt.xz", CLEAN + "GameThing\n");
        final Path refused = this.folder.resolve("report.tsv.private.tsv");
        assertThat(this.isClean()).isFalse();
        assertThat(refused).content().contains("GameThing");

        assertThat(LeakCheck.isClean(this.published, List.of(this.jar), List.of(this.names), this.report))
                .isFalse();

        assertThat(refused).doesNotExist();
        assertThat(this.report).content().startsWith("# leak check 1 red").doesNotContain("GameThing");
    }

    @Test
    void takesOurPackageOnlyAsAWholeWithANameBehindIt() throws IOException {
        final String ours = OwnWords.PACKAGE;
        final String owner = ours.substring(3, ours.lastIndexOf('.'));
        for (final String planted : List.of(
                ours.replace("mccallgraphs", "other.ReflectiveObj"),
                ours.replace("mccallgraphs", "other"),
                ours + "x.ReflectiveObj",
                "x" + ours + ".ReflectiveObj",
                ours + " ReflectiveObj",
                owner,
                "de." + ours.replace("mccallgraphs", "ReflectiveObj"))) {
            this.packed("classes.txt.xz", CLEAN + planted + "\n");
            this.requireRefused(owner);
        }
        for (final String planted :
                List.of(ours + ".", ours + ". ReflectiveObj", ours + ".7", ours + "." + ours + ".")) {
            this.packed("classes.txt.xz", CLEAN + planted);
            this.requireRefused("our package without a name");
        }
        this.packed("classes.txt.xz", CLEAN + ours + ".GameThing");
        this.requireRefused("GameThing");
    }

    @Test
    void isRedForANameInAFileOfNumbers() throws IOException {
        for (final String content : List.of(calls("GameThing", "77"), calls("77", "GameThing"))) {
            this.packed("calls.bin.xz", content);
            this.requireRefused("GameThing");
        }
        this.packed("calls.bin.xz", calls("77", "77"));
        this.packed("variables.bin.xz", variables("secret/GameThing"));
        this.requireRefused("GameThing");
    }

    /** The numbers count the methods of all classes sorted by name: game/A has 0 and 1, game/B 2 to 4. */
    @Test
    void isRedForABodyThatAPinnedFileHas() throws IOException {
        jar(this.jar, methods("game/B", "first", "second", "nobody"), methods("game/A", "nobody", "third"));
        for (final int solvers : new int[] {0, 4}) {
            this.packed("rest.txt.xz", "7 " + MARK + solvers + "m 7\n7 5 " + MARK + "1m\n");
            assertThat(this.isClean()).as("method %s", solvers).isTrue();
        }
        for (final int pinned : new int[] {1, 2, 3, 5, 99}) {
            this.packed("rest.txt.xz", "7 " + MARK + "0m 7\n7 5\n7 " + MARK + pinned + "m 7\n");
            this.requireRefused("the body of a method");
        }
        this.packed("rest.txt.xz", "7 " + MARK + "1m");
        this.requireRefused("the body of a method");
    }

    /** The first class of a name counts, and of several versions the one that Java 25 takes. */
    @Test
    void countsTheMethodsOfTheClassesThatJavaTakes() throws IOException {
        final byte[] plain = methods("game/A", "nobody");
        final byte[] later = methods("game/A", "body");
        for (final boolean hasVersions : new boolean[] {true, false}) {
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(this.jar))) {
                entry(out, "META-INF/versions/26/game/A.class", methods("game/A", "x", "y", "z"));
                entry(out, "META-INF/versions/21/game/A.class", later);
                entry(out, "game/A.class", plain);
                entry(
                        out,
                        "META-INF/MANIFEST.MF",
                        ("Manifest-Version: 1.0\nMulti-Release: " + hasVersions + "\n")
                                .getBytes(StandardCharsets.US_ASCII));
            }
            this.packed("rest.txt.xz", "7 " + MARK + "0m 7\n");
            assertThat(this.isClean()).as("versions %s", hasVersions).isNotEqualTo(hasVersions);
        }
    }

    /** What a writer makes that takes the texts of such a file for numbers: no byte of it is a letter. */
    @Test
    void isRedForANameWrittenAsNumbers() throws IOException {
        final String spelled = numbers("secret/GameThing".chars().asLongStream().toArray());
        assertThat(spelled).doesNotContainPattern("[A-Za-z0-9]");

        this.packed("calls.bin.xz", FIRST_ROW + numbers(3, 1, 16) + spelled + numbers(0, 0));
        this.requireRefused("another shape");
        this.packed("calls.bin.xz", calls("77", "77"));
        this.packed("variables.bin.xz", FIRST_ROW + numbers(1, 16) + spelled + numbers(0));
        this.requireRefused("another shape");
        this.packed("variables.bin.xz", variables("77"));
        this.packed("sets.bin.xz", FIRST_ROW + numbers(70_000) + spelled);
        this.requireRefused("GameThing");
        final String more = numbers("xxGameThing1".chars().asLongStream().toArray());
        this.packed("sets.bin.xz", FIRST_ROW + numbers(70_000) + more + numbers(70_000));
        this.requireRefused("GameThing");
    }

    @Test
    void isRedForAFileOfNumbersThatIsCutOffOrGoesOn() throws IOException {
        final String whole = calls("77", "77");
        for (final String content : List.of(whole.substring(0, whole.length() - 1), whole + numbers(5), "")) {
            this.packed("calls.bin.xz", content);
            this.requireRefused("another shape");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "digests.txt, GameThing",
        "inputs.tsv, lib secret:GameThing:1/GameThing-1.jar",
        "contents.tsv, GameThing.txt",
    })
    void isRedForANameInAReadableFile(final String file, final String row) throws IOException {
        Files.writeString(this.published.resolve(file), row + "\n", StandardOpenOption.APPEND);
        assertThat(this.isClean()).isFalse();
    }

    @Test
    void takesALibraryNameOnlyFromTheGivenLists() throws IOException {
        final String commit = "0123456789".repeat(4);
        final Path checksums = Files.writeString(
                this.folder.resolve("checksums.xml"),
                "<component group=\"org.other\" name=\"lib\" version=\"2\">\n<artifact name=\"lib-2.jar\">\n");
        final Path catalogue =
                Files.writeString(this.folder.resolve("versions.toml"), "[versions]\ntai-e = \"" + commit + "\"\n");
        final List<Path> lists = List.of(this.names, checksums, catalogue);
        final Path inputs = this.published.resolve("inputs.tsv");

        Files.writeString(
                inputs,
                "taie lib-2.jar " + DIGEST + "\nlib org.other:lib:2/lib-2.jar " + DIGEST + "\ntaie Tai-e-" + commit
                        + ".jar " + DIGEST + "\ntaie fetch-0.1.0-SNAPSHOT.jar " + DIGEST + "\n");
        assertThat(LeakCheck.isClean(this.published, List.of(this.jar), lists, this.report))
                .isTrue();
        assertThat(this.isClean()).isFalse();

        for (final String name :
                List.of("other-2.jar", "org.other:lib:3/lib-3.jar", "Tai-e-" + "9".repeat(40) + ".jar", "game-1.jar")) {
            Files.writeString(inputs, "taie " + name + " " + DIGEST + "\n");
            assertThat(LeakCheck.isClean(this.published, List.of(this.jar), lists, this.report))
                    .as(name)
                    .isFalse();
        }
    }

    @Test
    void isRedForAnUnknownFileWithoutNamingIt() throws IOException {
        Files.writeString(this.published.resolve("GameThing.txt"), "1\n");
        assertThat(this.isClean()).isFalse();
        assertThat(Files.readString(this.report)).doesNotContain("GameThing");
    }

    @Test
    void isRedForBytesBehindThePackedData() throws IOException {
        Files.writeString(this.published.resolve("classes.txt.xz"), "GameThing", StandardOpenOption.APPEND);
        assertThat(this.isClean()).isFalse();
    }

    @Test
    void isRedForAnotherPackedFormat() throws IOException {
        this.packed("classes.txt.xz", CLEAN, "--format=lzma");
        this.requireRefused("not to be unpacked");
    }

    @Test
    void takesNoOptionsOfXzFromOutside() throws IOException {
        Files.writeString(this.published.resolve("classes.txt.xz"), "GameThing", StandardOpenOption.APPEND);
        final ProcessBuilder other = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Duser.timezone=UTC",
                        "-Xmx64m",
                        "-cp",
                        System.getProperty("java.class.path"),
                        LeakCheckTest.class.getName(),
                        this.published.toString(),
                        this.jar.toString(),
                        this.names.toString(),
                        this.report.toString())
                .inheritIO();
        other.environment().put("XZ_OPT", "--single-stream");
        assertThat(other.start().onExit().join().exitValue()).isZero();
        assertThat(Files.readAllLines(this.report).getFirst()).endsWith("red");
    }

    @Test
    void isRedForAnEmptyFolder() throws IOException {
        final Path empty = Files.createDirectory(this.folder.resolve("empty"));
        assertThat(LeakCheck.isClean(empty, List.of(this.jar), List.of(this.names), this.report))
                .isFalse();
    }

    @Test
    void leavesNoOldReportIfItCannotRun() throws IOException {
        assertThat(this.isClean()).isTrue();
        final Path noJar = Files.writeString(this.folder.resolve("no.jar"), "no jar");
        assertThatThrownBy(() -> LeakCheck.isClean(this.published, List.of(noJar), List.of(this.names), this.report))
                .isInstanceOf(IOException.class);
        assertThat(this.report).doesNotExist();
    }

    @Test
    void takesNoPatternOrWordWithoutOriginIntoTheListOfOwnWords() {
        for (final String row : List.of("word", "word\t", "wor.*\torigin", "two words\torigin")) {
            assertThatThrownBy(() -> OwnWords.of(List.of(row))).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> OwnWords.of(List.of("word\ta", "word\tb"))).isInstanceOf(IOException.class);
    }

    private void requireRefused(final String what) throws IOException {
        assertThat(this.isClean()).isFalse();
        assertThat(Files.readString(this.folder.resolve("report.tsv.private.tsv")))
                .contains(what);
    }

    /** One text on the first list, and one place with a target by name and a set spelled out. */
    private static String calls(final String listed, final String target) {
        return FIRST_ROW
                + numbers(3, 1, listed.length())
                + listed
                + numbers(0, 1, 7, 1, 2, 1, 0, target.length())
                + target
                + numbers(0, 1, 70_000, 65, 97)
                + LAST_ROW;
    }

    private static String variables(final String method) {
        return FIRST_ROW + numbers(1, method.length()) + method + numbers(1, 4, 1, 12, 99) + LAST_ROW;
    }

    /** Numbers to the base of 96 with the bytes that are no letter, digit or mark, as the format says. */
    private static String numbers(final long... values) {
        final StringBuilder signs = new StringBuilder();
        for (char i = 0; signs.length() < 192; i++) {
            if (i != 1 && !Character.toString(i).matches("[A-Za-z0-9]")) {
                signs.append(i);
            }
        }
        final StringBuilder out = new StringBuilder();
        for (final long value : values) {
            long left = value;
            while (left >= 96) {
                out.append(signs.charAt(96 + (int) (left % 96)));
                left /= 96;
            }
            out.append(signs.charAt((int) left));
        }
        return out.toString();
    }

    private boolean isClean() throws IOException {
        return LeakCheck.isClean(this.published, List.of(this.jar), List.of(this.names), this.report, true);
    }

    private void packed(final String name, final String content) throws IOException {
        this.packed(name, content, "--format=xz");
    }

    private void packed(final String name, final String content, final String format) throws IOException {
        final Process xz = new ProcessBuilder("xz", format, "-c")
                .redirectOutput(this.published.resolve(name).toFile())
                .start();
        try (OutputStream out = xz.getOutputStream()) {
            out.write(content.getBytes(StandardCharsets.ISO_8859_1));
        }
        assertThat(xz.onExit().join().exitValue()).isZero();
    }

    /** A class file with a name, its version set by hand. */
    private static byte[] type(final String name, final int version) {
        final byte[] data = ClassFile.of().build(ClassDesc.ofInternalName(name), type -> {});
        data[7] = (byte) version;
        return data;
    }

    /** A class with these methods, all with a body but those called nobody. */
    private static byte[] methods(final String name, final String... methods) {
        return ClassFile.of().build(ClassDesc.ofInternalName(name), type -> {
            type.withField("field", ConstantDescs.CD_int, ClassFile.ACC_PUBLIC);
            for (final String method : methods) {
                if (method.equals("nobody")) {
                    type.withMethod(method, ConstantDescs.MTD_void, ClassFile.ACC_NATIVE, _ -> {});
                } else {
                    type.withMethodBody(method, ConstantDescs.MTD_void, 0, code -> code.return_());
                }
            }
        });
    }

    private static void entry(final JarOutputStream out, final String name, final byte[] content) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(content);
        out.closeEntry();
    }

    private static void jar(final Path path, final byte[]... types) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(path))) {
            for (int i = 0; i < types.length; i++) {
                entry(out, "type" + i + ".class", types[i]);
            }
        }
    }
}
