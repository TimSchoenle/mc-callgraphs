package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Names may differ, and only the names of the list; every other difference is found. */
class RenameProofTest {

    private static final List<String> LIST = List.of(
            "# a comment",
            "name\told.place\tnew.place",
            "name\told/place\tnew/place",
            "premise\tnumber 7 (read on Monday)\tno-foreign-reflection",
            "class\tnew/place/Added.class\tnot there before");
    private static final String ROW = "client@1\ta/B#c()V\t0123\tread by somebody\ta.B#field\n";

    private final RenameProof proof = new RenameProof(LIST);

    @Test
    void namesOfTheListMayDiffer() throws IOException {
        this.proof.options(
                "a:true;plugins:[old.place.One,old.place.Two]", "a:true;plugins:[new.place.One,new.place.Two]");
        this.proof.jar(
                Map.of("old/place/A.class", classFile("old/place/A", "old.place.property", 1)),
                Map.of(
                        "new/place/A.class",
                        classFile("new/place/A", "new.place.property", 1),
                        "new/place/Added.class",
                        classFile("new/place/Added", "x", 1)));

        assertThat(this.proof.faults()).isEmpty();
    }

    @Test
    void aClassThatWasLeftOutNeedsItsRowAndMayNotComeBack() throws IOException {
        final List<String> rows = List.of("name\told/place\tnew/place", "gone\tnew/place/Left.class\tnothing calls it");
        final Map<String, byte[]> old = Map.of("old/place/Left.class", classFile("old/place/Left", "x", 1));
        final RenameProof left = new RenameProof(rows);
        left.jar(old, Map.of());
        final RenameProof back = new RenameProof(rows);
        back.jar(old, Map.of("new/place/Left.class", classFile("new/place/Left", "x", 1)));
        this.proof.jar(old, Map.of());

        assertThat(left.faults()).isEmpty();
        assertThat(back.faults()).hasSize(1);
        assertThat(this.proof.faults()).hasSize(1);
    }

    @Test
    void anOptionValueChangedTogetherWithTheNamesIsFound() {
        this.proof.options("merge:16;plugins:[old.place.One]", "merge:17;plugins:[new.place.One]");

        assertThat(this.proof.faults()).containsExactly("options: merge:16 became merge:17");
    }

    @Test
    void anOptionThatIsNewIsFound() {
        this.proof.options("a:true", "a:true;b:true");

        assertThat(this.proof.faults()).containsExactly("options: 1 before, 2 now");
    }

    @Test
    void aPlugInThatIsNotOfTheListIsFound() {
        this.proof.options("plugins:[old.place.One]", "plugins:[other.place.One]");

        assertThat(this.proof.faults()).hasSize(1);
    }

    @Test
    void onlyTheReasonOfATableRowMayDiffer() throws IOException {
        this.table(ROW, "# another comment\n" + ROW.replace("read by somebody", "read by hand"));

        assertThat(this.proof.faults()).isEmpty();
    }

    @Test
    void aChangedKeyOfATableRowIsFound() throws IOException {
        this.table(ROW, ROW.replace("a/B#c()V", "a/B#d()V"));

        assertThat(this.proof.faults()).hasSize(1).first().asString().contains("a/B#d()V");
    }

    @Test
    void aChangedLastColumnOfATableRowIsFound() throws IOException {
        this.table(ROW, ROW.replace("a.B#field", "a.B#other"));

        assertThat(this.proof.faults()).hasSize(1);
    }

    @Test
    void aTableRowWithoutItsReasonIsFound() throws IOException {
        this.table(ROW, ROW.replace("read by somebody", ""));

        assertThat(this.proof.faults()).hasSize(1);
    }

    @Test
    void aTableRowThatIsGoneIsFound() throws IOException {
        this.table(ROW + ROW.replace("a/B", "a/C"), ROW);

        assertThat(this.proof.faults()).containsExactly("unsafe-offset-uses.tsv: 2 rows before, 1 now");
    }

    @Test
    void aChangedInstructionIsFound() throws IOException {
        this.proof.jar(
                Map.of("old/place/A.class", classFile("old/place/A", "x", 1)),
                Map.of("new/place/A.class", classFile("new/place/A", "x", 2)));

        assertThat(this.proof.faults()).containsExactly("class new/place/A.class");
    }

    @Test
    void aClassNobodyNamedIsFound() throws IOException {
        this.proof.jar(Map.of(), Map.of("new/place/Other.class", classFile("new/place/Other", "x", 1)));

        assertThat(this.proof.faults()).containsExactly("new new/place/Other.class");
    }

    @Test
    void aNoteMayDifferInCommentsReasonsAndPremiseNames() {
        this.note(
                "# by somebody\n#! accepted an-option number 7 (read on Monday)\na/B#c\tread on Monday\n",
                "# a heading\n#! accepted an-option no-foreign-reflection\na/B#c\tread by hand\n");

        assertThat(this.proof.faults()).isEmpty();
    }

    @Test
    void aNoteForAnotherOptionIsFound() {
        this.note("#! accepted an-option none\nab12\n", "#! accepted another-option none\nab12\n");

        assertThat(this.proof.faults()).hasSize(1);
    }

    @Test
    void aNoteWithAnotherPremiseIsFound() {
        this.note("#! accepted an-option number 8\nab12\n", "#! accepted an-option no-foreign-reflection\nab12\n");

        assertThat(this.proof.faults()).hasSize(1);
    }

    @Test
    void aNoteWithAnotherChecksumIsFound() {
        this.note("ab12\n", "ab13\n");

        assertThat(this.proof.faults()).hasSize(1);
    }

    private void table(final String old, final String now) throws IOException {
        this.proof.jar(
                Map.of("old/place/unsafe-offset-uses.tsv", bytes(old)),
                Map.of("new/place/unsafe-offset-uses.tsv", bytes(now)));
    }

    private void note(final String old, final String now) {
        this.proof.notes(Map.of("a.jar/mixer.pin", bytes(old)), Map.of("a.jar/mixer.pin", bytes(now)));
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** A class with a method that names a text and a number. */
    private static byte[] classFile(final String name, final String text, final int number) {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V25, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        final MethodVisitor method = writer.visitMethod(Opcodes.ACC_STATIC, "m", "()V", null, null);
        method.visitCode();
        method.visitLdcInsn(text);
        method.visitInsn(Opcodes.POP);
        method.visitIntInsn(Opcodes.BIPUSH, number);
        method.visitInsn(Opcodes.POP);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
