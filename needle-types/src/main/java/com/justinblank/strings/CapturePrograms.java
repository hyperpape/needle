package com.justinblank.strings;

/**
 * Program analysis shared by the capture machines. The Pike VM and the bounded
 * backtracker must agree exactly on the register layout, loop identities, and
 * the enclosing-loop sets that make up the dedup mask.
 */
final class CapturePrograms {

    private CapturePrograms() {
    }

    /** 2 * groupCount + 2 registers, always at least the two for the whole match. */
    static int registerCount(RegexInstr[] prog) {
        int maxSlot = -1;
        for (RegexInstr instr : prog) {
            if (instr.opcode == RegexInstr.Opcode.SAVE && instr.jumpTarget > maxSlot) {
                maxSlot = instr.jumpTarget;
            }
        }
        return Math.max(maxSlot, 1) + 1;
    }

    static int loopCount(RegexInstr[] prog) {
        int maxLoop = -1;
        for (RegexInstr instr : prog) {
            if (instr.loopId > maxLoop) {
                maxLoop = instr.loopId;
            }
        }
        return maxLoop + 1;
    }

    /**
     * For each instruction, the loop ids whose body contains it. A loop's body is the interval between its header
     * SPLIT (the SPLIT carrying the loop's id) and the {@code cutTarget} of its body-closing JUMP. Only those loops'
     * iteration-start state can affect a thread at that instruction, so only those bits are needed in the dedup key.
     */
    static int[][] computeEnclosingLoops(RegexInstr[] prog, int loopCount) {
        int[] header = new int[loopCount];
        int[] post = new int[loopCount];
        java.util.Arrays.fill(header, -1);
        java.util.Arrays.fill(post, -1);
        for (int i = 0; i < prog.length; i++) {
            RegexInstr instr = prog[i];
            if (instr.loopId >= 0) {
                if (instr.opcode == RegexInstr.Opcode.SPLIT) {
                    header[instr.loopId] = i;
                } else if (instr.opcode == RegexInstr.Opcode.JUMP && instr.cutTarget >= 0) {
                    post[instr.loopId] = instr.cutTarget;
                }
            }
        }
        int[][] enclosing = new int[prog.length][];
        for (int pc = 0; pc < prog.length; pc++) {
            int count = 0;
            for (int l = 0; l < loopCount; l++) {
                if (header[l] >= 0 && post[l] > header[l] && pc > header[l] && pc < post[l]) {
                    count++;
                }
            }
            int[] loops = new int[count];
            int index = 0;
            for (int l = 0; l < loopCount; l++) {
                if (header[l] >= 0 && post[l] > header[l] && pc > header[l] && pc < post[l]) {
                    loops[index++] = l;
                }
            }
            enclosing[pc] = loops;
        }
        return enclosing;
    }

    static int maxNestingDepth(int[][] enclosingLoops) {
        int maxDepth = 0;
        for (int[] loops : enclosingLoops) {
            if (loops.length > maxDepth) {
                maxDepth = loops.length;
            }
        }
        return maxDepth;
    }
}
