package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import de.timscho.mccallgraphs.packer.FileFact;
import de.timscho.mccallgraphs.store.GraphName;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What may lie in the folder of a release, asked of a made-up run and a made-up repository. */
class ReleaseFolderTest {
    private static final String SUM = "0f".repeat(32);

    @TempDir
    private Path folder;

    private Path run;
    private Path repository;
    private Path published;

    @BeforeEach
    void aPackedRun() throws IOException {
        this.repository = Files.createDirectory(this.folder.resolve("repository"));
        for (final String one : List.of("solve", "docs", "gradle", "finish")) {
            Files.createDirectories(this.repository.resolve(one).resolve("build"));
        }
        for (final String licence : List.of("COPYING", "COPYING.LESSER", "LICENSE-DATA", "THIRD-PARTY-NOTICES.md")) {
            Files.writeString(this.repository.resolve(licence), "text of " + licence);
        }
        Files.writeString(
                this.repository.resolve("solve").resolve("list.txt"),
                "RECIPE game side client SOLVER solve jar OPTION cs on a/place/Of#aContainer()V "
                        + "INPUT CLIENT RUNTIME release lib modules https example org\n");

        Files.writeString(this.repository.resolve("gradle.properties"), "version=0.1.0-SNAPSHOT");

        this.run = Files.createDirectory(this.folder.resolve("run"));
        this.published = Files.createDirectories(this.run.resolve("pack").resolve("published"));
        Files.writeString(this.published.resolve("calls.bin.xz"), "numbers");
        Files.writeString(this.published.resolve("contents.tsv"), "format\t1\n");
        this.report("green");
        final Path jar = this.folder.resolve("solve-1.jar");
        zip(jar, "de/timscho/mccallgraphs/Some.class", "ours");
        Files.createDirectory(this.run.resolve("start"));
        Files.writeString(
                this.run.resolve("start").resolve("command.txt"),
                Stream.of(
                                "-Dtai.run=" + SUM,
                                "-Dmccallgraphs.release=1.0",
                                "-Dmccallgraphs.jdkImage=runtime",
                                "-cp",
                                jar.toString(),
                                "de.timscho.mccallgraphs.solve.CallGraphRun",
                                "run",
                                "graph",
                                "work",
                                "client.jar")
                        .map(SolvedProgram::quoted)
                        .reduce("", (all, one) -> all + one + "\n"));
        Files.writeString(this.folder.resolve("addresses.tsv"), "solve-1.jar\t-\n");
        this.recipe("OPTION\tcs\ton\t-\t-\t-\t-\nOPTION\tcs\t-Xms12g 3g SNAPSHOT " + SUM + "\t-\t-\t-\t-\n");
        this.archive("solve/list.txt", "a/place/Of#aContainer()V\t3\n");
    }

    @Test
    void holdsTheFilesOfTheReleaseAndTheirSums() throws IOException {
        final List<FileFact> files = this.fill();

        final Path target = this.folder.resolve("release");
        final List<String> names = List.of(
                "COPYING",
                "COPYING.LESSER",
                "LICENSE-DATA",
                "THIRD-PARTY-NOTICES.md",
                "calls.bin.xz",
                "contents.tsv",
                "files.tsv",
                "recipe-files.zip",
                "recipe.tsv",
                "solve-1.jar");
        assertThat(files.stream().map(FileFact::file))
                .containsExactlyInAnyOrder(
                        Stream.concat(names.stream(), Stream.of("SHA256SUMS")).toArray(String[]::new));
        try (Stream<Path> there = Files.list(target)) {
            assertThat(there.map(one -> String.valueOf(one.getFileName())))
                    .containsExactlyInAnyOrderElementsOf(
                            files.stream().map(FileFact::file).toList());
        }
        assertThat(Files.readAllLines(target.resolve("SHA256SUMS")))
                .hasSize(names.size())
                .contains(Sums.of(this.published.resolve("calls.bin.xz")) + "  calls.bin.xz")
                .contains(Sums.of(target.resolve("files.tsv")) + "  files.tsv");
    }

    @Test
    void refusesAPublishedFileTheLeakCheckDidNotSee() throws IOException {
        Files.writeString(this.published.resolve("heap.bin.xz"), "one more");
        this.refused("the leak check was not green for exactly these files");

        Files.delete(this.published.resolve("heap.bin.xz"));
        Files.writeString(this.published.resolve("calls.bin.xz"), "numberz");
        this.refused("the leak check was not green for exactly these files");

        Files.writeString(this.published.resolve("calls.bin.xz"), "numbers");
        this.report("red");
        this.refused("the leak check was not green for exactly these files");
    }

    @Test
    void refusesARecipeWithAWordThatIsNotPublic() throws IOException {
        this.recipe("OPTION\tcs\t/home/somebody\t-\t-\t-\t-\n");
        this.refused("recipe.tsv has 2 words that stand nowhere in this repository: [home, somebody]");
    }

    /** A name in letters outside English must not be taken for a gap between words. */
    @Test
    void refusesAWordInOtherLetters() throws IOException {
        this.recipe("OPTION\tcs\t" + (char) 0x416 + "\t-\t-\t-\t-\n");
        this.refused("recipe.tsv has 1 words");
    }

    @Test
    void refusesAnArchiveWithAWordThatIsNotPublic() throws IOException {
        this.archive("solve/list.txt", "a/place/Of#secret()V\t3\n");
        this.refused("recipe-files.zip: solve/list.txt has 1 words that stand nowhere in this repository: [secret]");

        this.archive("solve/secret.txt", "on\n");
        this.refused("[secret]");

        Files.writeString(this.run.resolve("recipe-files.zip"), "on");
        this.refused("recipe-files.zip is no archive with files");
    }

    /** A jar that is built here can still hold classes that came from elsewhere. */
    @Test
    void refusesAJarWithCodeOfOthers() throws IOException {
        for (final String foreign : List.of("org/other/Some.class", "lib/other.jar")) {
            zip(this.folder.resolve("solve-1.jar"), foreign, "theirs");
            this.recipe("");
            this.refused("solve-1.jar holds 1 files with code of other projects, the first is " + foreign);
        }

        zip(this.folder.resolve("solve-1.jar"), "text.txt", "nothing");
        this.recipe("");
        this.refused("solve-1.jar holds no classes");
    }

    /** What a build leaves in the repository is nothing that everybody can read. */
    @Test
    void takesNoWordFromABuild() throws IOException {
        Files.writeString(this.repository.resolve("solve").resolve("build").resolve("log.txt"), "secret");
        this.archive("solve/list.txt", "secret\n");
        this.refused("[secret]");
    }

    private List<FileFact> fill() throws IOException {
        final Path target = this.folder.resolve("release");
        if (Files.exists(target)) {
            try (Stream<Path> old = Files.list(target)) {
                for (final Path one : old.toList()) {
                    Files.delete(one);
                }
            }
        }
        return new ReleaseFolder(this.run, this.repository, Files.createDirectories(target))
                .fill(new GraphName("client", "1.0", 1), this.folder.resolve("addresses.tsv"));
    }

    private void refused(final String why) {
        assertThatExceptionOfType(IOException.class).isThrownBy(this::fill).withMessageContaining(why);
        assertThat(this.folder.resolve("release").resolve("SHA256SUMS")).doesNotExist();
    }

    private void report(final String verdict) throws IOException {
        final StringBuilder rows = new StringBuilder("# leak check 1 " + verdict + "\n");
        for (final String name : List.of("calls.bin.xz", "contents.tsv")) {
            rows.append(String.join("\t", name, "1", Sums.of(this.published.resolve(name)), verdict, "0", "1\n"));
        }
        Files.writeString(this.run.resolve("pack").resolve("leak-check.tsv"), rows);
    }

    private void recipe(final String more) throws IOException {
        final Path jar = this.folder.resolve("solve-1.jar");
        Files.writeString(
                this.run.resolve("recipe.tsv"),
                "RECIPE\tgame\t1.0\t-\t-\t-\t-\nRECIPE\tside\tclient\t-\t-\t-\t-\nSOLVER\tsolve-1.jar\t-\t"
                        + Files.size(jar) + "\t-\t" + Sums.of(jar) + "\t-\n"
                        + input("CLIENT client", "client.jar")
                        + input("RUNTIME release", "release")
                        + input("RUNTIME lib/modules", "modules")
                        + more);
    }

    private static String input(final String name, final String file) {
        return String.join("\t", "INPUT", name, "-", "9", "-", SUM, "https://example.org/" + file) + "\n";
    }

    private void archive(final String name, final String content) throws IOException {
        zip(this.run.resolve("recipe-files.zip"), name, content);
    }

    private static void zip(final Path file, final String name, final String content) throws IOException {
        try (OutputStream out = Files.newOutputStream(file);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
