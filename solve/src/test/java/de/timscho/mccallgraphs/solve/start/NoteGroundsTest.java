package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.analysis.pta.plugin.util.LibraryData;

/** A reading of a library may rest on something the program does not do. A program that does it is refused. */
class NoteGroundsTest {

    @TempDir
    private Path folder;

    private List<String> grounds = List.of("nobody extends\tb/Base", "nobody names\tb/Mark");
    private List<String> noted = List.of();

    private Path jar(final String name, final Consumer<ClassBuilder> type) throws IOException {
        final Path jar = this.folder.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("a/Type.class"));
            out.write(ClassFile.of().build(ClassDesc.of("a.Type"), type));
            out.closeEntry();
        }
        return jar;
    }

    /** The faults of a program of one class, with a library whose note rules two things out. */
    private List<String> faults(final Consumer<ClassBuilder> type) throws IOException, RefusedException {
        final Path program = this.jar("program.jar", type);
        final LibraryNotes.Seen library = LibraryNotes.Seen.of(
                new Library("a:b:1", this.jar("library.jar", ignored -> {})), this.folder.resolve("views"));
        final Path notes = this.folder.resolve("notes");
        final Path modules = Files.writeString(this.folder.resolve("modules"), "the runtime");
        note(notes.resolve("library.jar"), this.noted, library.checksum());
        note(notes.resolve("jdk"), List.of(), Digests.of(modules));
        Table.write(notes.resolve("library.jar").resolve(NotesCheck.GROUNDS), this.grounds);
        final int right = NotesCheck.check(notes, List.of(library), modules, program);
        assertEquals(2, right);
        return List.of();
    }

    private static void note(final Path place, final List<String> further, final String checksum) throws IOException {
        Files.createDirectories(place);
        final List<String> lines = new ArrayList<>(further);
        lines.add(LibraryNotes.ACCEPTED + "reflection-client-jars no-foreign-reflection");
        lines.add(checksum);
        Table.write(place.resolve(LibraryNotes.WHOLE), lines);
    }

    private List<Fault> refused(final Consumer<ClassBuilder> type) {
        return assertThrows(RefusedException.class, () -> this.faults(type)).faults();
    }

    @Test
    void aProgramThatDoesNeitherIsGood() throws IOException, RefusedException {
        assertEquals(List.of(), this.faults(type -> type.withSuperclass(ClassDesc.of("b.Another"))));
    }

    @Test
    void aSubclassIsRefused() {
        assertEquals(
                List.of(new Fault(Fault.Kind.NOTE_GROUND, "a/Type extends b/Base")),
                this.refused(type -> type.withSuperclass(ClassDesc.of("b.Base"))));
    }

    @Test
    void aNameIsRefused() {
        assertEquals(
                List.of(new Fault(Fault.Kind.NOTE_GROUND, "a/Type names b/Mark")),
                this.refused(type -> type.withField("marked", ClassDesc.of("b.Mark"), ClassFile.ACC_PRIVATE)));
    }

    /** A typing error must not switch the check off. */
    @ParameterizedTest
    @ValueSource(strings = {"nobody extend\tb/Base", "nobody extends b/Base", "nobody names\t", "nobody names\tb.Mark"})
    void aGroundNobodyCanReadIsRefused(final String ground) {
        this.grounds = List.of(ground);

        assertEquals(
                List.of(new Fault(
                        Fault.Kind.NOTE_UNKNOWN,
                        "library.jar grounds.tsv: a ground this check does not know: " + ground)),
                this.refused(type -> {}));
    }

    /** The solver would end the run at such a line, half a minute after its start. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "#! nobody-extends b/Base",
                "#! accepted reflection-client-jars",
                "#! accepted no-such-option why"
            })
    void aLineTheSolverRefusesIsRefusedBeforeTheSolve(final String line) {
        this.noted = List.of(line);

        assertEquals(
                Set.of(Fault.Kind.NOTE_UNKNOWN, Fault.Kind.NOTE_ACCEPTANCE),
                this.refused(type -> {}).stream().map(Fault::kind).collect(Collectors.toSet()));
    }

    /** A table with a wrong name would be read by nobody. */
    @Test
    void aFileOfAnUnknownKindIsRefused() throws IOException {
        Files.createDirectories(this.folder.resolve("notes/library.jar"));
        Files.writeString(this.folder.resolve("notes/library.jar/ground.txt"), "");

        assertEquals(
                List.of(new Fault(
                        Fault.Kind.NOTE_UNKNOWN, "library.jar: a kind of note this check does not know: ground.txt")),
                this.refused(type -> {}));
    }

    /** The start puts the lists of a run beside the notes. */
    @Test
    void aListBesideTheNotesIsNoNote() throws IOException, RefusedException {
        Files.createDirectories(this.folder.resolve("notes/container-owners"));
        Files.writeString(this.folder.resolve("notes/container-owners/12ab.txt"), "a.Type\n");

        assertEquals(List.of(), this.faults(type -> {}));
    }

    /** What the repository says itself must be readable for the solver. */
    @Test
    void theSolverReadsEveryNoteOfTheRepository() throws IOException {
        try (Stream<Path> walk = Files.walk(Path.of("libraries"))) {
            final List<Path> notes =
                    walk.filter(file -> file.toString().matches(".*\\.pins?")).toList();

            assertFalse(notes.isEmpty());
            notes.forEach(note -> assertFalse(LibraryData.accepted(note).isEmpty(), note.toString()));
        }
    }
}
