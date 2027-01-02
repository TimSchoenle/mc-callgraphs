package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A library without a note of a person lets the analysis run, and the check behind it is red. */
class UnreadLibraryTest {

    @TempDir
    private Path folder;

    private Path notes;

    @BeforeEach
    void makeTheFolderOfTheNotes() throws IOException {
        this.notes = Files.createDirectories(this.folder.resolve("notes"));
    }

    private LibraryNotes.Seen library(final String file, final String entry) throws IOException {
        final Path jar = this.folder.resolve(file);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry(entry));
            out.write(ClassFile.of().build(ClassDesc.of("a.Type"), type -> {}));
            out.closeEntry();
        }
        return LibraryNotes.Seen.of(new Library("a:b:1", jar), this.folder.resolve("views-" + file));
    }

    private void note(final LibraryNotes.Seen seen, final String line) throws IOException {
        final Path place =
                Files.createDirectories(this.notes.resolve(seen.library().file()));
        Table.write(
                place.resolve(LibraryNotes.WHOLE),
                List.of(line, LibraryNotes.ACCEPTED + "reflection-client-jars no-foreign-reflection", seen.checksum()));
    }

    @Test
    void onlyALibraryWithClassesAndWithoutANoteIsUnread() throws IOException {
        final LibraryNotes.Seen read = this.library("read.jar", "a/Type.class");
        final LibraryNotes.Seen without = this.library("without.jar", "a/picture.bin");
        final LibraryNotes.Seen fresh = this.library("fresh.jar", "a/Type.class");
        this.note(read, "# read by a person");
        final List<LibraryNotes.Seen> all = List.of(read, without, fresh);

        assertEquals(List.of("fresh.jar"), LibraryNotes.complete(this.notes, all));
        assertEquals(List.of("fresh.jar"), LibraryNotes.unread(this.notes, all));
    }

    /** The program's note, copied into the repository as it is, is still no reading. */
    @Test
    void aCopiedNoteOfTheProgramIsNoReading() throws IOException {
        final LibraryNotes.Seen copied = this.library("copied.jar", "a/Type.class");
        LibraryNotes.complete(this.notes, List.of(copied));

        assertEquals(List.of(), LibraryNotes.complete(this.notes, List.of(copied)));
        assertEquals(List.of("copied.jar"), LibraryNotes.unread(this.notes, List.of(copied)));
    }

    @Test
    void theCheckIsRedWithAnUnreadLibraryAndSaysHowMany() throws IOException {
        final RunFolder run = new RunFolder(this.folder.resolve("run"));
        Files.createDirectories(run.start());

        Table.write(run.unread(), List.of("secret.jar", "other.jar"));
        final RunChecks.Row red = RunChecks.libraries(run);
        Table.write(run.unread(), List.of());
        final RunChecks.Row green = RunChecks.libraries(run);

        assertEquals(RunChecks.Verdict.RED, red.verdict());
        assertTrue(red.said().contains("not read: 2 libraries"));
        assertFalse(red.toString().contains("secret"));
        assertEquals(RunChecks.Verdict.GREEN, green.verdict());
    }
}
