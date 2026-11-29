package com.justinblank.strings;

/**
 * Encodes a capture-tagged {@link RegexInstr} program into a flat int array for
 * embedding in a generated matcher class, and decodes it back at runtime.
 *
 * <p>Format: {@code [magic, instructionCount, instruction...]}. Each instruction
 * is {@code [opcode, start, end, jumpTarget, loopId, cutTarget, splitCount,
 * splitTargets...]}. Priorities are not needed by the capture machines.</p>
 */
public final class CaptureProgramCodec {

    private static final int MAGIC = 0x4E43414D; // "NCAM"

    private CaptureProgramCodec() {
    }

    public static int[] encode(RegexInstr[] program) {
        int size = 2;
        for (RegexInstr instr : program) {
            size += 7 + instr.splitTargets.length;
        }
        int[] encoded = new int[size];
        int index = 0;
        encoded[index++] = MAGIC;
        encoded[index++] = program.length;
        for (RegexInstr instr : program) {
            encoded[index++] = instr.opcode.ordinal();
            encoded[index++] = instr.start;
            encoded[index++] = instr.end;
            encoded[index++] = instr.jumpTarget;
            encoded[index++] = instr.loopId;
            encoded[index++] = instr.cutTarget;
            encoded[index++] = instr.splitTargets.length;
            for (int target : instr.splitTargets) {
                encoded[index++] = target;
            }
        }
        return encoded;
    }

    public static RegexInstr[] decode(int[] encoded) {
        if (encoded == null || encoded.length < 2 || encoded[0] != MAGIC) {
            throw new IllegalArgumentException("Invalid encoded capture program");
        }
        int count = encoded[1];
        RegexInstr[] program = new RegexInstr[count];
        int index = 2;
        for (int i = 0; i < count; i++) {
            RegexInstr.Opcode opcode = RegexInstr.Opcode.values()[encoded[index++]];
            char start = (char) encoded[index++];
            char end = (char) encoded[index++];
            int jumpTarget = encoded[index++];
            int loopId = encoded[index++];
            int cutTarget = encoded[index++];
            int splitCount = encoded[index++];
            int[] splitTargets = new int[splitCount];
            for (int s = 0; s < splitCount; s++) {
                splitTargets[s] = encoded[index++];
            }
            RegexInstr instr = new RegexInstr(opcode, start, end, jumpTarget, splitTargets);
            instr.loopId = loopId;
            instr.cutTarget = cutTarget;
            program[i] = instr;
        }
        return program;
    }
}
