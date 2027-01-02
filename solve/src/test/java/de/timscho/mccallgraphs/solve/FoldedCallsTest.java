package de.timscho.mccallgraphs.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The list of the calls that a fold takes out. */
class FoldedCallsTest {

    private static final ClassDesc OWNER = ClassDesc.of("a.Game");
    private static final MethodTypeDesc ANSWER = MethodTypeDesc.of(ConstantDescs.CD_boolean);

    @TempDir
    private Path folder;

    private Path jar(final String name, final String entry, final Consumer<CodeBuilder> code) throws IOException {
        final byte[] bytes = ClassFile.of()
                .build(
                        OWNER,
                        type -> type.withMethodBody(
                                "run", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code));
        final Path file = this.folder.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new ZipEntry(entry));
            out.write(bytes);
        }
        return file;
    }

    private Path game() throws IOException {
        return this.jar(
                "game.jar",
                "a/Game.class",
                code -> code.invokestatic(OWNER, "isClient", ANSWER)
                        .pop()
                        .invokestatic(OWNER, "isServer", ANSWER)
                        .pop()
                        .return_());
    }

    @Test
    void aReplacedCallIsFoldedAndCodeWithoutAWayToItIsDead() throws IOException {
        final Path folded = this.jar(
                "folded.jar",
                "a/Game.class",
                code -> code.iconst_1()
                        .nop()
                        .nop()
                        .pop()
                        .nop()
                        .nop()
                        .nop()
                        .nop()
                        .return_());
        assertEquals(
                List.of("a/Game#run()V\t0\tfolded\tisClient()Z", "a/Game#run()V\t4\tdead\tisServer()Z"),
                List.copyOf(FoldedCalls.between(this.game(), folded)));
    }

    @Test
    void aFoldedCopyWithoutAClassIsRefused() throws IOException {
        final Path folded = this.jar("folded.jar", "a/Other.class", CodeBuilder::return_);
        final Path game = this.game();
        assertThrows(ZipException.class, () -> FoldedCalls.between(game, folded));
    }

    @Test
    void aRunThatFoldsButLeftNoFoldedCopyIsRefused() throws IOException {
        final Path game = this.game();
        assertThrows(IOException.class, () -> RunAccess.writeFoldedCalls(this.folder, game, true));
    }

    @Test
    void aListWithoutTheOtherFactsIsRefused() {
        assertThrows(IOException.class, () -> RunAccess.writeFoldedCalls(this.folder, this.folder, false));
    }

    @Test
    void theListHasTheFirstLineOfTheOtherFilesAndItsCount() throws IOException {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(this.folder.resolve("classes.txt.gz")))) {
            out.write("# raw 3 classes 0123\na/Game\n# end 1\n".getBytes(StandardCharsets.UTF_8));
        }
        FoldedCalls.write(this.folder, new TreeSet<>(List.of("one", "two")));
        try (InputStream in = new GZIPInputStream(Files.newInputStream(this.folder.resolve("folded.txt.gz")))) {
            assertEquals(
                    "# raw 3 folded 0123\none\ntwo\n# end 2\n", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
