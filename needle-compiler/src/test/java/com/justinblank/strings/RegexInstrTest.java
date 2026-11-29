package com.justinblank.strings;

import com.justinblank.strings.RegexAST.Node;
import org.junit.jupiter.api.Test;

import static com.justinblank.strings.RegexInstr.Opcode.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class RegexInstrTest {

    /** The default program is untagged: capture boundaries are invisible. */
    @Test
    void plainProgramHasNoSaves() {
        RegexInstr[] instrs = RegexInstrBuilder.createNFA(RegexParser.parse("(ab)c", 0));
        for (RegexInstr instr : instrs) {
            assertTrue(instr.opcode != SAVE);
        }
    }

    /** The tagged program brackets each group with SAVE 2k / SAVE 2k+1. */
    @Test
    void taggedProgramBracketsCaptures() {
        Node ast = RegexParser.parse("(ab)c", 0);
        RegexInstr[] instrs = RegexInstrBuilder.createTaggedNFA(ast);
        assertEquals(SAVE, instrs[0].opcode);
        assertEquals(2, instrs[0].jumpTarget); // group 1 opens
        assertEquals(CHAR_RANGE, instrs[1].opcode);
        assertEquals(CHAR_RANGE, instrs[2].opcode);
        assertEquals(SAVE, instrs[3].opcode);
        assertEquals(3, instrs[3].jumpTarget); // group 1 closes
        assertEquals(CHAR_RANGE, instrs[4].opcode); // the 'c'
        long saves = java.util.Arrays.stream(instrs).filter(i -> i.opcode == SAVE).count();
        assertEquals(2, saves);
    }

    /** Non-capturing groups produce no SAVE markers. */
    @Test
    void nonCapturingGroupsAreNotTagged() {
        RegexInstr[] instrs = RegexInstrBuilder.createTaggedNFA(RegexParser.parse("(?:ab)c", 0));
        assertEquals(0, java.util.Arrays.stream(instrs).filter(i -> i.opcode == SAVE).count());
    }
}
