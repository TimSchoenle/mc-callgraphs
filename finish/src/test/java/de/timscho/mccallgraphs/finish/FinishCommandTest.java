package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.packer.FrontEnd;
import de.timscho.mccallgraphs.packer.NumbersForm;
import de.timscho.mccallgraphs.packer.PackException;
import de.timscho.mccallgraphs.packer.PinnedFiles;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * A small program goes the whole way: it is solved with the Java it runs on, its result is packed, and the graph is made
 * again from the published form. No file of a game is needed.
 */
@Tag("slow")
@EnabledOnOs(value = OS.WINDOWS, disabledReason = "the solver reads the Java library of Windows only")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FinishCommandTest {
    private static final String PROGRAM = """
            package small;

            import java.io.IOException;

            public final class Main {
                private final String[] names;

                private Main(String[] names) {
                    this.names = names;
                }

                public static void main(String[] args) {
                    Main made = new Main(args);
                    System.out.println("made " + made);
                    System.out.println(counted(made));
                    try {
                        System.in.read();
                    } catch (IOException e) {
                        System.out.println(e);
                    }
                }

                static int counted(Main one) {
                    try {
                        return one.names.length;
                    } catch (NullPointerException e) {
                        return e.hashCode();
                    }
                }

                static void declares() throws IOException, InterruptedException { }

                @Override
                public String toString() {
                    return "main";
                }
            }
            """;

    private static final Path MODULE = Path.of("../solve");

    @TempDir
    private static Path root;

    private static Path run = Path.of("");

    private final ByteArrayOutputStream console = new ByteArrayOutputStream();

    @BeforeAll
    static void solve() throws IOException, InterruptedException {
        run = root.resolve("run");
        SolvedProgram.solve(run, PROGRAM);
    }

    @AfterEach
    void showsNothingOfTheProgram() {
        assertThat(this.lines())
                .allMatch(line -> line.startsWith("public: "))
                .noneMatch(line -> line.contains("small"));
    }

    private int pack(final Path folder) {
        return new FinishCommand(
                        MODULE,
                        Path.of("solver-addresses.tsv"),
                        new PrintStream(this.console, true, StandardCharsets.UTF_8))
                .run(List.of("pack", folder.toString()));
    }

    private List<String> lines() {
        return this.console.toString(StandardCharsets.UTF_8).lines().toList();
    }

    private static List<String> rows(final Path file) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            return Arrays.asList(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1).split("\n", -1));
        }
    }

    private static List<Path> files(final Path folder) throws IOException {
        try (Stream<Path> all = Files.list(folder)) {
            return all.sorted().toList();
        }
    }

    private static byte[] content(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file);
                InputStream content = file.toString().endsWith(".gz") ? new GZIPInputStream(in) : in) {
            return content.readAllBytes();
        }
    }

    @Test
    @Order(1)
    void aDamagedOrMixedRunIsRefused(@TempDir final Path folder) throws IOException {
        final List<String> faults = new ArrayList<>();
        final List<Plant> plants = List.of(
                new Plant("not checked", one -> Files.delete(one.resolve("recipe.tsv"))),
                new Plant(
                        "calls.bin.gz is not the file",
                        one -> append(one.resolve("raw2").resolve("calls.bin.gz"))),
                new Plant(
                        "flows.txt.gz is not the file",
                        one -> append(one.resolve("raw2").resolve("flows.txt.gz"))),
                new Plant(
                        "another run",
                        one -> replace(
                                one.resolve("start").resolve("command.txt"), SolvedProgram.RUN, "cd".repeat(32))),
                new Plant("another program", one -> {
                    replace(one.resolve("graph").resolve("key.pending"), "client ", "client 0");
                    SolvedProgram.list(one);
                }),
                new Plant("merged arrays", one -> {
                    Packed.write(
                            one.resolve("merged").resolve("merged-arrays.txt.gz"),
                            "# merged 1",
                            "L 0 1",
                            " small.Main[]",
                            "A 0 mock MergedReflectiveArray none",
                            "# end 1 1");
                    SolvedProgram.list(one);
                }),
                new Plant("open.txt.gz is of another run or kind", one -> {
                    Files.copy(one.resolve("raw2").resolve("starts.txt.gz"), one.resolve("other"));
                    final Path open = one.resolve("raw2").resolve("open.txt.gz");
                    final String old = Sums.of(open);
                    final long size = Files.size(open);
                    Files.delete(open);
                    Files.move(one.resolve("other"), open);
                    replace(
                            one.resolve("raw2").resolve("facts.txt"),
                            size + "\t" + old,
                            Files.size(open) + "\t" + Sums.of(open));
                    SolvedProgram.list(one);
                }));
        for (final Plant plant : plants) {
            final Path copy = folder.resolve(Integer.toString(faults.size()));
            copy(run, copy);
            plant.change().make(copy);
            assertThat(this.pack(copy)).as(plant.fault()).isEqualTo(FinishCommand.RED);
            assertThat(this.lines().getLast())
                    .isEqualTo("public: pack: RED, 1 fault of the kind RUN, see faults.txt in the run's folder");
            assertThat(copy.resolve(FinishCommand.PACK)).doesNotExist();
            assertThat(copy.resolve("faults.txt")).content().as(plant.fault()).contains(plant.fault());
            faults.add(plant.fault());
        }
        assertThat(faults).hasSize(7);
    }

    /** A fault that is put into a copy of the run, and what has to be said of it. */
    private record Plant(String fault, Change change) {}

    @FunctionalInterface
    private interface Change {
        void make(Path run) throws IOException;
    }

    private static void append(final Path file) throws IOException {
        final byte[] data = Files.readAllBytes(file);
        final byte[] more = Arrays.copyOf(data, data.length + 1);
        Files.write(file, more);
    }

    private static void replace(final Path file, final String old, final String changed) throws IOException {
        final String text = Files.readString(file);
        assertThat(text).contains(old);
        Files.writeString(file, text.replace(old, changed));
    }

    private static void copy(final Path from, final Path to) throws IOException {
        final List<Path> all;
        try (Stream<Path> walk = Files.walk(from)) {
            all = walk.sorted().toList();
        }
        for (final Path one : all) {
            if (!one.startsWith(from.resolve("work"))) {
                Files.copy(one, to.resolve(from.relativize(one).toString()));
            }
        }
    }

    @Test
    @Order(2)
    void theResultIsPackedAndMadeAgain() throws IOException, PackException {
        final int code = this.pack(run);
        final Path faults = run.resolve("faults.txt");
        assertThat(code)
                .as(Files.exists(faults) ? Files.readString(faults) : "")
                .isEqualTo(FinishCommand.GOOD);
        assertThat(this.lines()).endsWith("public: pack: leak check green", "public: pack: GREEN");
        assertThat(run.resolve(FinishCommand.UNFINISHED)).doesNotExist();

        final Path stored = run.resolve(FinishCommand.PACK).resolve(FinishCommand.STORED);
        final List<String> names = files(stored).stream()
                .map(path -> String.valueOf(path.getFileName()))
                .toList();
        assertThat(names)
                .containsExactly(
                        "calls.bin.gz",
                        "classes.txt.gz",
                        "code.txt.gz",
                        "contexts.txt.gz",
                        "decided.txt.gz",
                        "derived.txt.gz",
                        "facts.txt",
                        "fields.txt.gz",
                        "folded.txt.gz",
                        "heap.bin.gz",
                        "key.txt",
                        "merged-arrays.txt.gz",
                        "methods.txt.gz",
                        "objects.txt.gz",
                        "open.txt.gz",
                        "sets.bin.gz",
                        "starts.txt.gz",
                        "unreached.txt.gz",
                        "variables.bin.gz");
        assertThat(Files.readAllLines(stored.resolve("facts.txt")))
                .startsWith("# raw 3 facts " + SolvedProgram.RUN)
                .endsWith("# end " + names.size())
                .anyMatch(row -> row.startsWith("flows.txt.gz\tleft out\t"));

        final RunCommand command = RunCommand.read(run.resolve("start").resolve("command.txt"));
        final Path again = root.resolve("again");
        NumbersForm.rebuild(
                run.resolve(FinishCommand.PACK).resolve(FinishCommand.PUBLISHED),
                new PinnedFiles(command.program(), List.of(), command.runtime()),
                new FrontEnd(command.runtime().resolve("bin").resolve("java"), command.solver(), 1500),
                again,
                Files.createDirectory(root.resolve("work-again")));
        for (final String name : names) {
            if (!name.equals("facts.txt")) { // it has the checksums of the packed files, which are packed anew
                assertThat(content(again.resolve(name))).as(name).isEqualTo(content(stored.resolve(name)));
            }
        }
    }

    @Test
    @Order(3)
    void theRulesSayWhatTheyKnowOfTheProgram() throws IOException {
        final List<String> rows = rows(
                run.resolve(FinishCommand.PACK).resolve(FinishCommand.STORED).resolve("derived.txt.gz"));
        assertThat(rows.stream().filter(row -> row.startsWith("rule\t")).map(row -> row.split("\t", -1)[1]))
                .containsExactly("declared-exceptions", "jvm-exceptions", "joinings", "gson-write", "native-handles");
        assertThat(rows)
                .contains("small/Main#declares()V\t-\tjava.io.IOException,java.lang.InterruptedException")
                .contains("java/io/FileInputStream#read0()I\tnative\tjava.io.IOException")
                .contains("M small/Main#counted(Lsmall/Main;)I")
                .anyMatch(row -> row.startsWith("dynamic-known\tsmall/Main#main([Ljava/lang/String;)V[")
                        && row.endsWith("]\tnothing")); // the compiler makes a text of the object before
        final int counted = rows.indexOf("M small/Main#counted(Lsmall/Main;)I");
        assertThat(rows.get(counted + 1)).endsWith(" value caught-more * NullPointerException");
    }

    @Test
    @Order(4)
    void aPackedRunIsNotPackedOnceMore() throws IOException {
        assertThat(this.pack(run)).isEqualTo(FinishCommand.RED);
        assertThat(run.resolve("faults.txt")).content().contains("packed already");
        assertThat(Objects.requireNonNull(
                        run.resolve(FinishCommand.PACK).toFile().list()))
                .hasSize(4);
    }

    /** The run has no whole recipe, so there is no release of it. What comes before the recipe is asked here. */
    @Test
    @Order(5)
    void aReleaseIsMadeOnlyOfAGraphThatCanBeMadeAgain() throws IOException {
        assertThat(this.release()).isEqualTo(FinishCommand.RED);
        assertThat(this.lines())
                .contains("public: release: the graph was made again from its published form: 18 files");
        assertThat(run.resolve("faults.txt")).content().contains("recipe.tsv has a row of another form");

        this.console.reset();
        final Path published = run.resolve(FinishCommand.PACK).resolve(FinishCommand.PUBLISHED);
        Files.copy(
                published.resolve("fields.txt.xz"),
                published.resolve("classes.txt.xz"),
                StandardCopyOption.REPLACE_EXISTING);
        assertThat(this.release()).isEqualTo(FinishCommand.RED);
        assertThat(this.lines()).noneMatch(line -> line.contains("made again"));
        assertThat(run.resolve(FinishCommand.RELEASE)).doesNotExist();
    }

    private int release() throws IOException {
        return new FinishCommand(
                        MODULE,
                        Files.writeString(run.resolve("addresses.tsv"), ""),
                        new PrintStream(this.console, true, StandardCharsets.UTF_8))
                .run(List.of("release", run.toString(), "client-0.1-1"));
    }
}
