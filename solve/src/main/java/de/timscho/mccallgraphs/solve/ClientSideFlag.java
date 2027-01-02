package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * The field a client-side getter returns, and what each constructor of the getter's owner and its subclasses writes
 * into it. The getter's body is exactly {@code return this.field}, the field a private final instance boolean of the
 * owner that only the owner's constructors write. A constructor writes false when every write, and every
 * {@code this(...)} or {@code super(...)} call on the path to one, hands the constant 0 or an unmodified parameter that
 * is the constant 0 at the caller; anything else is unknown.
 */
final class ClientSideFlag {

    private static final String CONSTRUCTOR = "<init>";
    private static final String BOOLEAN = "Z";
    /** The value of a constructor that always writes false. */
    private static final int FALSE = -1;
    /** The value of a constructor that may write anything; a value of 0 or more is the index of the parameter. */
    private static final int UNKNOWN = -2;
    /** The instructions of {@code return this.field}. */
    private static final int GETTER_INSTRUCTIONS = 3;

    private final Map<String, ClassNode> client;
    private final String owner;
    private final String field;
    private final Map<String, Integer> constructors = new HashMap<>();

    /**
     * Reads the field the getter returns.
     *
     * @param client the client's classes by internal name
     * @param owner the getter's owner
     * @param getter the getter's name and descriptor
     * @throws IllegalStateException if the getter does not just return a private final field of its owner, or a method
     *     of the owner that is no constructor writes it
     */
    ClientSideFlag(final Map<String, ClassNode> client, final String owner, final String getter) {
        this.client = client;
        this.owner = owner;
        this.field = this.returnedField(getter);
        for (final MethodNode method : this.node(owner).methods) {
            if (!CONSTRUCTOR.equals(method.name) && this.writesField(method)) {
                throw new IllegalStateException(
                        "the method " + owner + "#" + method.name + method.desc + " writes the client-side field");
            }
        }
    }

    /**
     * Returns whether the getter answers false on every instance a class's constructors make.
     *
     * @param type the owner or a subclass of it
     * @return whether the class has a constructor and every one writes false
     */
    boolean isAlwaysFalse(final String type) {
        boolean any = false;
        for (final MethodNode method : this.node(type).methods) {
            if (CONSTRUCTOR.equals(method.name)) {
                if (this.value(type, method.desc) != FALSE) {
                    return false;
                }
                any = true;
            }
        }
        return any;
    }

    private String returnedField(final String getter) {
        final MethodNode method = find(this.node(this.owner), getter);
        final List<AbstractInsnNode> code = method == null ? List.of() : code(method);
        if (code.size() == GETTER_INSTRUCTIONS
                && isThis(code.get(0))
                && code.get(1) instanceof final FieldInsnNode read
                && read.getOpcode() == Opcodes.GETFIELD
                && this.owner.equals(read.owner)
                && code.get(2).getOpcode() == Opcodes.IRETURN
                && this.isPrivateFinalBoolean(read.name)) {
            return read.name;
        }
        throw new IllegalStateException("the client-side getter " + this.owner + "#" + getter
                + " does not just return a private final boolean of its owner");
    }

    /** The instructions of a method without its labels, lines and frames. */
    private static List<AbstractInsnNode> code(final MethodNode method) {
        final List<AbstractInsnNode> code = new ArrayList<>();
        for (final AbstractInsnNode instruction : method.instructions) {
            if (instruction.getOpcode() >= 0) {
                code.add(instruction);
            }
        }
        return code;
    }

    private boolean isPrivateFinalBoolean(final String name) {
        final int wanted = Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL;
        for (final FieldNode declared : this.node(this.owner).fields) {
            if (declared.name.equals(name) && BOOLEAN.equals(declared.desc)) {
                return (declared.access & (wanted | Opcodes.ACC_STATIC)) == wanted;
            }
        }
        return false;
    }

    private boolean writesField(final MethodNode method) {
        for (final AbstractInsnNode instruction : method.instructions) {
            if (this.isWrite(instruction)) {
                return true;
            }
        }
        return false;
    }

    private boolean isWrite(final AbstractInsnNode instruction) {
        return instruction instanceof final FieldInsnNode write
                && write.getOpcode() == Opcodes.PUTFIELD
                && this.field.equals(write.name)
                && BOOLEAN.equals(write.desc);
    }

    /** What a constructor writes; a chain met again, or one that does not resolve, is unknown. */
    private int value(final String type, final String descriptor) {
        final String key = type + descriptor;
        final Integer known = this.constructors.putIfAbsent(key, UNKNOWN);
        if (known != null) {
            return known;
        }
        final ClassNode node = this.client.get(type);
        final MethodNode constructor = node == null ? null : find(node, CONSTRUCTOR + descriptor);
        final int result = constructor == null ? UNKNOWN : this.compute(type, constructor);
        this.constructors.put(key, result);
        return result;
    }

    private int compute(final String type, final MethodNode constructor) {
        final Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new SourceInterpreter()).analyze(type, constructor);
        } catch (final AnalyzerException e) {
            throw new IllegalStateException("cannot read the constructor " + type + "#" + constructor.desc, e);
        }
        final Body body = new Body(constructor, Arrays.asList(frames));
        Integer common = null;
        for (int index = 0; index < frames.length; index++) {
            final Integer value = frames[index] == null
                    ? null
                    : this.written(type, body, constructor.instructions.get(index), frames[index]);
            if (value != null) {
                if (common != null && !common.equals(value)) {
                    return UNKNOWN;
                }
                common = value;
            }
        }
        return common == null ? UNKNOWN : common;
    }

    /** What an instruction writes into the field of {@code this}; null if it writes nothing. */
    private @Nullable Integer written(
            final String type, final Body body, final AbstractInsnNode instruction, final Frame<SourceValue> frame) {
        final int top = frame.getStackSize() - 1;
        if (this.isWrite(instruction) && this.owner.equals(type)) {
            return body.isThis(frame.getStack(top - 1)) ? body.source(frame.getStack(top)) : UNKNOWN;
        }
        if (!(instruction instanceof final MethodInsnNode call) || !CONSTRUCTOR.equals(call.name)) {
            return null;
        }
        final int arguments = Type.getArgumentTypes(call.desc).length;
        final SourceValue receiver = frame.getStack(top - arguments);
        if (body.isNew(receiver) || this.isAboveOwner(type, call)) {
            return null;
        }
        if (!body.isThis(receiver)) {
            return UNKNOWN;
        }
        final int target = this.value(call.owner, call.desc);
        return target < 0 ? target : body.source(frame.getStack(top - arguments + 1 + target));
    }

    /** Whether a constructor call of the owner goes to its superclass, whose constructors do not write the field. */
    private boolean isAboveOwner(final String type, final MethodInsnNode call) {
        return this.owner.equals(type) && call.owner.equals(this.node(type).superName);
    }

    private ClassNode node(final String type) {
        final ClassNode node = this.client.get(type);
        if (node == null) {
            throw new IllegalStateException("the client declares no class " + type);
        }
        return node;
    }

    private static @Nullable MethodNode find(final ClassNode node, final String nameDesc) {
        for (final MethodNode method : node.methods) {
            if ((method.name + method.desc).equals(nameDesc)) {
                return method;
            }
        }
        return null;
    }

    private static boolean isThis(final AbstractInsnNode instruction) {
        return instruction instanceof final VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == 0;
    }

    /** The data flow of a constructor. */
    private record Body(MethodNode method, List<@Nullable Frame<SourceValue>> frames) {

        /** Whether a value is {@code this} on every path. */
        boolean isThis(final SourceValue value) {
            return !value.insns.isEmpty() && value.insns.stream().allMatch(ClientSideFlag::isThis) && !this.isStored(0);
        }

        /** Whether a value is an object a {@code new} of this body allocates, on every path. */
        boolean isNew(final SourceValue value) {
            return !value.insns.isEmpty() && value.insns.stream().allMatch(this::isNew);
        }

        private boolean isNew(final AbstractInsnNode instruction) {
            if (instruction.getOpcode() != Opcodes.DUP) {
                return instruction.getOpcode() == Opcodes.NEW;
            }
            final Frame<SourceValue> frame = this.frames.get(this.method.instructions.indexOf(instruction));
            return frame != null && this.isNew(frame.getStack(frame.getStackSize() - 1));
        }

        /** False for the constant 0 on every path, the index of an unmodified parameter, else unknown. */
        int source(final SourceValue value) {
            if (!value.insns.isEmpty()
                    && value.insns.stream().allMatch(source -> source.getOpcode() == Opcodes.ICONST_0)) {
                return FALSE;
            }
            if (value.insns.size() == 1
                    && value.insns.iterator().next() instanceof final VarInsnNode load
                    && load.getOpcode() == Opcodes.ILOAD
                    && !this.isStored(load.var)) {
                return this.parameter(load.var);
            }
            return UNKNOWN;
        }

        private int parameter(final int variable) {
            final Type[] types = Type.getArgumentTypes(this.method.desc);
            int slot = 1;
            for (int index = 0; index < types.length; index++) {
                if (slot == variable) {
                    return index;
                }
                slot += types[index].getSize();
            }
            return UNKNOWN;
        }

        private boolean isStored(final int variable) {
            for (final AbstractInsnNode instruction : this.method.instructions) {
                final boolean store = instruction instanceof final VarInsnNode access
                        && access.getOpcode() >= Opcodes.ISTORE
                        && access.getOpcode() <= Opcodes.ASTORE
                        && access.var == variable;
                final boolean increment = instruction instanceof final IincInsnNode added && added.var == variable;
                if (store || increment) {
                    return true;
                }
            }
            return false;
        }
    }
}
