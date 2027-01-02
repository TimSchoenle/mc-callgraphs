package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.timscho.mccallgraphs.solve.RunAccess;
import java.io.IOException;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A native method that could call a method of the game unseen is found, and each reason why one cannot is proven. */
class OpenNativesTest {

    private static final ClassDesc BASE = ClassDesc.of("lib.Base");
    private static final ClassDesc CALLS = ClassDesc.of("lib.Calls");
    private static final String OBJECT = "lib/Calls#call(Ljava/lang/Object;)V";
    private static final String OPEN = "lib/Calls#call(Llib/Base;)V";

    @TempDir
    private Path folder;

    private Path jar(final String name, final Map<String, Consumer<ClassBuilder>> types) throws IOException {
        final Path jar = this.folder.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (final Map.Entry<String, Consumer<ClassBuilder>> type : types.entrySet()) {
                out.putNextEntry(new ZipEntry(type.getKey().replace('.', '/') + ".class"));
                out.write(ClassFile.of().build(ClassDesc.of(type.getKey()), type.getValue()));
            }
        }
        return jar;
    }

    private static MethodTypeDesc taking(final ClassDesc parameter) {
        return MethodTypeDesc.of(ConstantDescs.CD_void, parameter);
    }

    private static Consumer<ClassBuilder> calling(final ClassDesc parameter) {
        return type -> type.withMethodBody(
                "run",
                taking(parameter),
                ClassFile.ACC_STATIC,
                code -> code.aload(0)
                        .invokestatic(CALLS, "call", taking(parameter))
                        .return_());
    }

    /** What is found in a library with a native method that gets the parameter, beside a program of one class. */
    private Map<String, OpenNatives.Reason> found(
            final ClassDesc parameter, final Consumer<ClassBuilder> program, final String... callbacks)
            throws IOException {
        final Path library = this.jar(
                "library.jar",
                Map.of(
                        "lib.Base", type -> {},
                        "lib.Middle", type -> type.withSuperclass(BASE),
                        "lib.Calls",
                                type -> type.withMethod(
                                        "call",
                                        taking(parameter),
                                        ClassFile.ACC_STATIC | ClassFile.ACC_NATIVE,
                                        method -> {})));
        final LibraryNotes.Seen seen =
                LibraryNotes.Seen.of(new Library("a:b:1", library), this.folder.resolve("views"));
        return OpenNatives.of(
                this.jar("program.jar", Map.of("game.Type", program)),
                List.of(seen),
                this.folder.resolve("notes"),
                Set.of(callbacks));
    }

    @Test
    void aTypeOfTheLibraryIsHarmlessUntilTheGameExtendsIt() throws IOException {
        assertEquals(Map.of(OPEN, OpenNatives.Reason.TYPE), this.found(BASE, calling(BASE)));
        assertEquals(
                Map.of(OPEN, OpenNatives.Reason.UNREAD),
                this.found(BASE, calling(BASE).andThen(type -> type.withSuperclass(ClassDesc.of("lib.Middle")))));
    }

    @Test
    void anObjectArrivesOnlyIfSomebodyNamesTheMethod() throws IOException {
        assertEquals(Map.of(OBJECT, OpenNatives.Reason.NOT_NAMED), this.found(ConstantDescs.CD_Object, type -> {}));
        assertEquals(
                Map.of(OBJECT, OpenNatives.Reason.UNREAD),
                this.found(ConstantDescs.CD_Object, calling(ConstantDescs.CD_Object)));
    }

    @Test
    void aKnownCallbackIsNoFault() throws IOException {
        assertEquals(
                Map.of(OBJECT, OpenNatives.Reason.CALLBACK),
                this.found(ConstantDescs.CD_Object, calling(ConstantDescs.CD_Object), OBJECT));
    }

    /** The table stands beside the note of exactly that jar, and a row must say where the source is. */
    @Test
    void aSourceThatWasReadCountsForItsJarOnly() throws IOException {
        final Path notes = this.folder.resolve("notes");
        Files.createDirectories(notes.resolve("library.jar"));
        Files.createDirectories(notes.resolve("another.jar"));
        Table.write(notes.resolve("another.jar").resolve(OpenNatives.READ), List.of(OBJECT + "\tsource.c"));
        Table.write(notes.resolve("library.jar").resolve(OpenNatives.READ), List.of(OBJECT + "\t"));
        assertEquals(
                Map.of(OBJECT, OpenNatives.Reason.UNREAD),
                this.found(ConstantDescs.CD_Object, calling(ConstantDescs.CD_Object)));

        Table.write(notes.resolve("library.jar").resolve(OpenNatives.READ), List.of(OBJECT + "\tsource.c"));
        assertEquals(
                Map.of(OBJECT, OpenNatives.Reason.SOURCE),
                this.found(ConstantDescs.CD_Object, calling(ConstantDescs.CD_Object)));
    }

    /** The analysis has a rule for an interface, and nobody extends a final class or a number. */
    @Test
    void aParameterWithARuleIsNotNamed() throws IOException {
        for (final ClassDesc covered : List.of(
                ClassDesc.of("java.lang.Runnable"), ConstantDescs.CD_String, ConstantDescs.CD_int.arrayType())) {
            assertEquals(Map.of(), this.found(covered, type -> {}));
        }
        assertEquals(
                List.of(OpenNatives.Reason.UNREAD),
                List.copyOf(this.found(
                                ClassDesc.of("java.lang.Runnable").arrayType(),
                                calling(ClassDesc.of("java.lang.Runnable").arrayType())
                                        .andThen(type -> type.withInterfaceSymbols(ClassDesc.of("java.lang.Runnable"))))
                        .values()));
    }

    @Test
    void theCheckCountsTheOffsetsTheRunReadItself() throws IOException {
        final RunFolder one = new RunFolder(this.folder.resolve("offsets"));
        Files.createDirectories(one.root());
        Files.writeString(
                one.log(),
                "INFO " + RunAccess.OFFSETS_SETTLED + "a#b()V: no offset\nINFO " + RunAccess.OFFSETS_SETTLED
                        + "a#c()J: " + RunAccess.EVERY_FIELD + "\nanother line\n");

        final RunChecks.Row row = RunChecks.offsets(one);

        assertEquals(RunChecks.Verdict.GREEN, row.verdict());
        assertTrue(row.said().contains("2 methods without a row, every field for 1 of them"));
    }

    @Test
    void anUnreadOneMakesTheFinishedRunRed() throws IOException {
        final RunFolder one = new RunFolder(this.folder.resolve("run"));
        Files.createDirectories(one.root());
        Table.write(
                one.natives(),
                List.of(OpenNatives.Reason.TYPE.words() + "\ta", OpenNatives.Reason.SOURCE.words() + "\tb"));
        assertEquals(RunChecks.Verdict.GREEN, RunChecks.natives(one).verdict());

        Table.write(
                one.natives(),
                List.of(OpenNatives.Reason.TYPE.words() + "\ta", OpenNatives.Reason.UNREAD.words() + "\tb"));
        final RunChecks.Row red = RunChecks.natives(one);

        assertEquals(RunChecks.Verdict.RED, red.verdict());
        assertTrue(red.toString().contains("not read: 1 of 2 native methods"));
        assertFalse(red.toString().contains("\tb"));
    }
}
