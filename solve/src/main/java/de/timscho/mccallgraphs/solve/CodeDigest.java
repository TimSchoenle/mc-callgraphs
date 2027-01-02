package de.timscho.mccallgraphs.solve;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The digest of a method's code: its instructions, operands, jump targets and exception handlers, without line numbers,
 * local names, frames and the order of the constant pool. Equal code has equal digests in each class file that holds it.
 */
final class CodeDigest extends MethodVisitor {

    private final MessageDigest digest;

    /** The numbers of the labels, in the order the code names them. */
    private final Map<Label, Integer> labels = new HashMap<>();

    CodeDigest() {
        super(Opcodes.ASM9);
        try {
            this.digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
    }

    /** The digest of what was visited, as hexadecimal digits; ends the visit. */
    String hex() {
        return HexFormat.of().formatHex(this.digest.digest());
    }

    /** Adds the parts of an instruction, each with its length, so that no two sequences of parts are equal bytes. */
    private void add(final @Nullable Object... parts) {
        this.digest.update((byte) parts.length);
        for (final Object part : parts) {
            final String text = this.text(part);
            this.digest.update((text.length() + ":" + text).getBytes(StandardCharsets.UTF_8));
        }
    }

    private String text(final @Nullable Object part) {
        return switch (part) {
            case null -> "null";
            case Label label -> "L" + this.labels.computeIfAbsent(label, named -> this.labels.size());
            // Two values that are not equal may have one text.
            case Float value -> "float " + Float.floatToRawIntBits(value);
            case Double value -> "double " + Double.doubleToRawLongBits(value);
            default -> part.getClass().getSimpleName() + " " + part;
        };
    }

    @Override
    public void visitInsn(final int opcode) {
        this.add("insn", opcode);
    }

    @Override
    public void visitIntInsn(final int opcode, final int operand) {
        this.add("int", opcode, operand);
    }

    @Override
    public void visitVarInsn(final int opcode, final int index) {
        this.add("var", opcode, index);
    }

    @Override
    public void visitTypeInsn(final int opcode, final String type) {
        this.add("type", opcode, type);
    }

    @Override
    public void visitFieldInsn(final int opcode, final String owner, final String name, final String descriptor) {
        this.add("field", opcode, owner, name, descriptor);
    }

    @Override
    public void visitMethodInsn(
            final int opcode,
            final String owner,
            final String name,
            final String descriptor,
            final boolean isInterface) {
        this.add("method", opcode, owner, name, descriptor, isInterface);
    }

    @Override
    public void visitInvokeDynamicInsn(
            final String name, final String descriptor, final Handle bootstrap, final Object... arguments) {
        this.add("indy", name, descriptor, bootstrap, arguments.length);
        this.add(arguments);
    }

    @Override
    public void visitJumpInsn(final int opcode, final Label label) {
        this.add("jump", opcode, label);
    }

    @Override
    public void visitLabel(final Label label) {
        this.add("label", label);
    }

    @Override
    public void visitLdcInsn(final Object constant) {
        this.add("ldc", constant);
    }

    @Override
    public void visitIincInsn(final int index, final int increment) {
        this.add("iinc", index, increment);
    }

    @Override
    public void visitTableSwitchInsn(final int min, final int max, final Label otherwise, final Label... cases) {
        this.add("table", min, max, otherwise);
        this.add((Object[]) cases);
    }

    @Override
    public void visitLookupSwitchInsn(final Label otherwise, final int[] keys, final Label[] cases) {
        this.add("lookup", otherwise);
        this.add((Object[]) cases);
        for (final int key : keys) {
            this.add("key", key);
        }
    }

    @Override
    public void visitMultiANewArrayInsn(final String descriptor, final int dimensions) {
        this.add("multi", descriptor, dimensions);
    }

    @Override
    public void visitTryCatchBlock(
            final Label start, final Label end, final Label handler, final @Nullable String type) {
        this.add("catch", start, end, handler, type);
    }
}
