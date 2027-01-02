package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A reading of a library may rest on something the program does not do. A program that does it is refused. */
class NoteGroundsTest {

    @TempDir
    private Path folder;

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
        note(notes.resolve("library.jar"), "b/Base", library.checksum());
        note(notes.resolve("jdk"), "b/Other", Digests.of(modules));
        final int right = NotesCheck.check(notes, List.of(library), modules, program);
        assertEquals(2, right);
        return List.of();
    }

    private static void note(final Path place, final String unextended, final String checksum) throws IOException {
        Files.createDirectories(place);
        Table.write(
                place.resolve(LibraryNotes.WHOLE),
                List.of(
                        "#! nobody-extends " + unextended,
                        "#! nobody-names b/Mark",
                        LibraryNotes.ACCEPTED + "reflection-client-jars no-foreign-reflection",
                        checksum));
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
}
