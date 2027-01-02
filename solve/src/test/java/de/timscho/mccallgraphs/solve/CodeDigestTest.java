package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** The digest of a method's code tells every two codes apart and does not depend on what is no code. */
class CodeDigestTest {

    private static final Handle FIRST = new Handle(Opcodes.H_INVOKESTATIC, "p/A", "a", "()V", false);
    private static final Handle SECOND = new Handle(Opcodes.H_INVOKESTATIC, "p/A", "b", "()V", false);

    private static String digest(final Consumer<MethodVisitor> code) {
        final CodeDigest digest = new CodeDigest();
        code.accept(digest);
        return digest.hex();
    }

    @Test
    void everyPartOfTheCodeCounts() {
        final Label start = new Label();
        final Label end = new Label();
        final List<Consumer<MethodVisitor>> codes = new ArrayList<>(List.of(
                code -> {},
                code -> code.visitInsn(Opcodes.POP),
                code -> code.visitInsn(Opcodes.DUP),
                code -> code.visitIntInsn(Opcodes.BIPUSH, 1),
                code -> code.visitIntInsn(Opcodes.BIPUSH, 2),
                code -> code.visitVarInsn(Opcodes.ALOAD, 1),
                code -> code.visitVarInsn(Opcodes.ALOAD, 2),
                code -> code.visitTypeInsn(Opcodes.NEW, "p/A"),
                code -> code.visitTypeInsn(Opcodes.NEW, "p/B"),
                code -> code.visitFieldInsn(Opcodes.GETFIELD, "p/A", "f", "I"),
                code -> code.visitFieldInsn(Opcodes.GETFIELD, "p/B", "f", "I"),
                code -> code.visitFieldInsn(Opcodes.GETFIELD, "p/A", "g", "I"),
                code -> code.visitMethodInsn(Opcodes.INVOKESTATIC, "p/A", "m", "()V", false),
                code -> code.visitMethodInsn(Opcodes.INVOKESTATIC, "p/A", "m", "()V", true),
                code -> code.visitMethodInsn(Opcodes.INVOKESTATIC, "p/A", "n", "()V", false),
                code -> code.visitMethodInsn(Opcodes.INVOKESTATIC, "p/A", "m", "()I", false),
                code -> code.visitInvokeDynamicInsn("i", "()V", FIRST),
                code -> code.visitInvokeDynamicInsn("i", "()V", SECOND),
                code -> code.visitInvokeDynamicInsn("i", "()V", FIRST, FIRST),
                code -> code.visitInvokeDynamicInsn("i", "()V", FIRST, SECOND),
                code -> code.visitLdcInsn("1"),
                code -> code.visitLdcInsn(1),
                code -> code.visitLdcInsn(1L),
                code -> code.visitLdcInsn(1.0f),
                code -> code.visitLdcInsn(1.0),
                code -> code.visitLdcInsn(Double.longBitsToDouble(0x7ff8000000000000L)),
                code -> code.visitLdcInsn(Double.longBitsToDouble(0x7ff8000000000001L)),
                code -> code.visitLdcInsn(Float.intBitsToFloat(0x7fc00000)),
                code -> code.visitLdcInsn(Float.intBitsToFloat(0x7fc00001)),
                code -> code.visitLdcInsn(FIRST),
                code -> code.visitLdcInsn(SECOND),
                code -> code.visitLdcInsn(new ConstantDynamic("c", "I", FIRST)),
                code -> code.visitLdcInsn(new ConstantDynamic("c", "I", SECOND)),
                code -> code.visitIincInsn(1, 1),
                code -> code.visitIincInsn(1, 2),
                code -> code.visitMultiANewArrayInsn("[[I", 1),
                code -> code.visitMultiANewArrayInsn("[[I", 2)));
        codes.add(code -> jump(code, start, end, start));
        codes.add(code -> jump(code, start, end, end));
        codes.add(code -> table(code, start, end, start, end));
        codes.add(code -> table(code, start, end, end, start));
        codes.add(code -> lookup(code, start, end, 1, start));
        codes.add(code -> lookup(code, start, end, 2, start));
        codes.add(code -> lookup(code, start, end, 1, end));
        codes.add(code -> code.visitFieldInsn(Opcodes.GETFIELD, "p/A", "fString g", "I"));
        codes.add(code -> code.visitFieldInsn(Opcodes.GETFIELD, "p/AString f", "g", "I"));
        codes.add(code -> caught(code, start, end, "p/A"));
        codes.add(code -> caught(code, start, end, "p/B"));
        codes.add(code -> caught(code, start, end, null));

        assertThat(codes.stream().map(CodeDigestTest::digest)).doesNotHaveDuplicates();
    }

    private static void jump(final MethodVisitor code, final Label start, final Label end, final Label target) {
        code.visitLabel(start);
        code.visitJumpInsn(Opcodes.GOTO, target);
        code.visitLabel(end);
    }

    private static void table(
            final MethodVisitor code, final Label start, final Label end, final Label first, final Label second) {
        code.visitLabel(start);
        code.visitLabel(end);
        code.visitTableSwitchInsn(0, 1, start, first, second);
    }

    private static void lookup(
            final MethodVisitor code, final Label start, final Label end, final int key, final Label otherwise) {
        code.visitLabel(start);
        code.visitLabel(end);
        code.visitLookupSwitchInsn(otherwise, new int[] {key}, new Label[] {end});
    }

    private static void caught(
            final MethodVisitor code, final Label start, final Label end, final @Nullable String type) {
        code.visitTryCatchBlock(start, end, end, type);
        code.visitLabel(start);
        code.visitLabel(end);
    }

    @Test
    void lineNumbersAndLocalNamesAreNoCode() {
        final Label label = new Label();
        final Consumer<MethodVisitor> numbered = code -> {
            code.visitLabel(label);
            code.visitLineNumber(7, label);
            code.visitLocalVariable("local", "I", null, label, label, 0);
        };
        assertThat(digest(numbered)).isEqualTo(digest(code -> code.visitLabel(new Label())));
    }
}
