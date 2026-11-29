package com.justinblank.strings;

import java.util.Arrays;

public class RegexInstr {

    enum Opcode {
        CHAR_RANGE,
        JUMP,
        SPLIT,
        MATCH,
        /** Zero-width marker recording a capture boundary; jumpTarget holds the slot. */
        SAVE;
    }

    final Opcode opcode;
    final char start;
    final char end;
    final int jumpTarget;
    final int[] splitTargets;
    int priority = 0;

    /**
     * For repetition-header SPLITs and body-closing JUMPs, identifies which loop
     * this is. Used by the Pike VM to implement the JDK's rule that an
     * iteration which consumes no input terminates the loop.
     */
    int loopId = -1;
    /** For a body-closing JUMP: where to go when the iteration was empty-progress. */
    int cutTarget = -1;

    private static final int[] EMPTY = new int[0];

    RegexInstr(Opcode opcode, char start, char end, int jumpTarget, int[] splitTargets) {
        this.opcode = opcode;
        this.start = start;
        this.end = end;
        this.jumpTarget = jumpTarget;
        this.splitTargets = splitTargets;
    }

    static RegexInstr jump(int target, int priority) {
        RegexInstr jump =  new RegexInstr(Opcode.JUMP, 'a', 'a', target, EMPTY);
        jump.updatePriority(priority);
        return jump;
    }

    static RegexInstr split(int[] splitTargets, int priority) {
        for (int i = 0; i < splitTargets.length; i++) {
            if (splitTargets[i] < 0) {
                throw new IllegalArgumentException("Target" + i + " cannot be < 0, target=" + splitTargets[i]);
            }
        }
        RegexInstr split = new RegexInstr(Opcode.SPLIT, 'a', 'a', -1, splitTargets);
        split.updatePriority(priority);
        return split;
    }

    static RegexInstr charRange(char c1, char c2, int priority) {
        RegexInstr range = new RegexInstr(Opcode.CHAR_RANGE, c1, c2, -1, EMPTY);
        range.updatePriority(priority);
        return range;
    }

    static RegexInstr save(int slot, int priority) {
        RegexInstr save = new RegexInstr(Opcode.SAVE, 'a', 'a', slot, EMPTY);
        save.updatePriority(priority);
        return save;
    }

    static RegexInstr match(int priority) {
        RegexInstr instr = new RegexInstr(Opcode.MATCH, 'a', 'a', -1, EMPTY);
        instr.updatePriority(priority);
        return instr;
    }

    private void updatePriority(int priority) {
        if (priority > this.priority) {
            this.priority = priority;
        }
    }

    public String toString() {
        if (opcode.equals(Opcode.MATCH)) {
            return "Match, priority=" + priority;
        }
        else if (opcode.equals(Opcode.JUMP)) {
            String cut = cutTarget >= 0 ? ", cutTarget=" + cutTarget + ", loopId=" + loopId : "";
            return "Jump: " + jumpTarget + ", priority=" + priority + cut;
        }
        else if (opcode.equals(Opcode.SAVE)) {
            return "Save: " + jumpTarget;
        }
        else if (opcode.equals(Opcode.SPLIT)) {
            return "Split: " + Arrays.toString(splitTargets) + ", priority=" + priority;
        }
        else {
            return "Char: " + start + ", "+ end + ", priority=" + priority;
        }
    }
}

