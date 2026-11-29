package com.justinblank.strings;

import com.justinblank.strings.RegexAST.*;

import java.util.*;

import static com.justinblank.strings.RegexInstr.Opcode.JUMP;
import static com.justinblank.strings.RegexInstr.Opcode.SPLIT;

class RegexInstrBuilder {

    static final int STARTING_PRIORITY = 1;
    /** Assigns identities to open-ended repetitions for empty-iteration cuts. */
    private int loopCounter = 0;
    private int maxPriority = STARTING_PRIORITY;
    private final boolean leftMostLongest;
    /** When true, CaptureNode boundaries emit SAVE instructions. */
    private final boolean emitSaves;
    /** When true, build the program with RE2/Go leftmost-longest capture priorities. */
    private final boolean leftmostLongestCaptures;

    private RegexInstrBuilder(boolean leftMostLongest, boolean emitSaves) {
        this(leftMostLongest, emitSaves, false);
    }

    private RegexInstrBuilder(boolean leftMostLongest, boolean emitSaves, boolean leftmostLongestCaptures) {
        this.leftMostLongest = leftMostLongest;
        this.emitSaves = emitSaves;
        this.leftmostLongestCaptures = leftmostLongestCaptures;
    }

    private RegexInstrBuilder(boolean leftMostLongest) {
        this(leftMostLongest, false);
    }

    public static RegexInstr[] createNFA(Node ast) {
        return createNFA(ast, true);
    }

    public static RegexInstr[] createNFA(Node ast, boolean leftMostLongest) {
        return new RegexInstrBuilder(leftMostLongest, false).build(ast);
    }

    /**
     * Builds an instruction program tagged with SAVE markers for capture
     * boundaries. The extra zero-width instructions are not understood by the
     * DFA compilation pipeline or the legacy NFA search, so this program is only
     * for capture-aware matchers (the Pike VM).
     */
    public static RegexInstr[] createTaggedNFA(Node ast) {
        return new RegexInstrBuilder(false, true).build(ast);
    }

    /**
     * Builds a SAVE-tagged program with RE2/Go leftmost-longest capture
     * priorities. Nullable repetitions are compiled the same way Go's regexp
     * compiler does, so an empty final iteration cannot overwrite the captures
     * of the preceding iteration.
     */
    public static RegexInstr[] createLeftmostLongestTaggedNFA(Node ast) {
        return new RegexInstrBuilder(false, true, true).build(ast);
    }

    protected RegexInstr[] build(Node ast) {
        List<RegexInstr> instructions = new ArrayList<>();
        createPartial(ast, instructions);
        instructions.add(RegexInstr.match(priorityForMatch(instructions)));
        resolveJumps(instructions);
        assert checkRep(instructions);
        return instructions.toArray(new RegexInstr[0]);
    }


    private int priorityForMatch(List<RegexInstr> instructions) {
        int matchIndex = instructions.size();
        int priority = Integer.MAX_VALUE;
        for (var instr : instructions) {
            if (instr.opcode == RegexInstr.Opcode.JUMP) {
                if (instr.jumpTarget == matchIndex) {
                    priority = Math.min(priority, instr.priority);
                }
            }
            else if (instr.opcode == RegexInstr.Opcode.SPLIT) {
                for (var splitTarget : instr.splitTargets) {
                    if (splitTarget == matchIndex) {
                        priority = Math.min(priority, instr.priority);
                        break;
                    }
                }
            }
        }
        return priority;
    }

    private void resolveJumps(List<RegexInstr> regex) {
        for (int i = 0; i < regex.size(); i++) {
            RegexInstr instr = regex.get(i);
            if (instr.opcode == JUMP) {
                int resolvedTarget = getResolvedJump(regex, instr.jumpTarget);
                // TODO: document...I have no recollection why this would happen
                if (resolvedTarget != -1) {
                    RegexInstr resolvedJump = RegexInstr.jump(resolvedTarget, instr.priority);
                    resolvedJump.loopId = instr.loopId;
                    resolvedJump.cutTarget = instr.cutTarget;
                    regex.set(i, resolvedJump);
                }
            }
            else if (instr.opcode == SPLIT) {
                int[] resolved = new int[instr.splitTargets.length];
                for (var j = 0; j < instr.splitTargets.length; j++) {
                    int resolvedTarget = getResolvedJump(regex, instr.splitTargets[j]);
                    if (resolvedTarget == -1) {
                        resolvedTarget = instr.splitTargets[j];
                    }
                    resolved[j] = resolvedTarget;
                }
                RegexInstr resolvedSplit = RegexInstr.split(resolved, instr.priority);
                resolvedSplit.loopId = instr.loopId;
                regex.set(i, resolvedSplit);
            }
        }
    }

    private int getResolvedJump(List<RegexInstr> regex, int jump) {
        RegexInstr target = regex.get(jump);
        int resolvedTarget = -1;
        while (target.opcode == JUMP) {
            resolvedTarget = target.jumpTarget;
            target = regex.get(resolvedTarget);
        }
        return resolvedTarget;
    }

    private boolean checkRep(List<RegexInstr> regex) {
        for (var instr : regex) {
            if (instr.opcode == JUMP) {
                assert regex.get(instr.jumpTarget).opcode != JUMP;
            }
            else if (instr.opcode == SPLIT) {
                for (var i = 0; i < instr.splitTargets.length; i++) {
                    assert regex.get(instr.splitTargets[i]).opcode != JUMP;
                }
            }
        }
        return true;
    }

    protected void createPartial(Node ast, List<RegexInstr> instrs) {
        if (ast instanceof CaptureNode) {
            CaptureNode capture = (CaptureNode) ast;
            if (!emitSaves) {
                // capture boundaries only matter to capture-aware matchers; keep
                // the programs used for DFA compilation and search unchanged
                createPartial(capture.node, instrs);
            }
            else {
                // slot 2k records where group k opened, 2k+1 where it closed.
                // SAVEs inherit the surrounding priority so priority-ordered
                // simulation treats them as transparent
                int priority = maxPriority;
                instrs.add(RegexInstr.save(2 * capture.captureIndex, priority));
                createPartial(capture.node, instrs);
                instrs.add(RegexInstr.save(2 * capture.captureIndex + 1, priority));
            }
        }
        else if (ast instanceof Concatenation) {
            Concatenation c = (Concatenation) ast;
            createPartial(c.head, instrs);
            createPartial(c.tail, instrs);
        }
        else if (ast instanceof Repetition) {
            Repetition r = (Repetition) ast;
            if (leftmostLongestCaptures) {
                createLeftmostLongestStar(r.node, instrs);
                return;
            }
            createGreedyStar(r.node, instrs);
        }
        else if (ast instanceof CountedRepetition) {
            CountedRepetition countedRepetition = (CountedRepetition) ast;
            if (leftmostLongestCaptures) {
                createLeftmostLongestCounted(countedRepetition, instrs);
                return;
            }
            int repetition = 0;

            if (countedRepetition.max == -1) {
                for (; repetition < countedRepetition.min; repetition++) {
                    createPartial(countedRepetition.node, instrs);
                }

                createGreedyStar(countedRepetition.node, instrs);
            }
            else {
                for (; repetition < countedRepetition.min; repetition++) {
                    createPartial(countedRepetition.node, instrs);
                }
                List<Integer> switchLocations = new ArrayList<>();
                for (; repetition < countedRepetition.max; repetition++) {
                    switchLocations.add(instrs.size());
                    instrs.add(null);
                    createPartial(countedRepetition.node, instrs);
                }
                int finalLocation = instrs.size();
                for (Integer switchLocation : switchLocations) {
                    // Greedy prefers another iteration.
                    RegexInstr newInstr = RegexInstr.split(new int[]{switchLocation + 1, finalLocation}, maxPriority);
                    instrs.set(switchLocation, newInstr);
                }
            }
        }
        else if (ast instanceof Union) {
            Union a = (Union) ast;

            int splitIndex = instrs.size();
            if (!(a.left instanceof Union)) {
                instrs.add(null);
            }
            int firstSplitTarget = instrs.size();

            int firstAlternativePriority = maxPriority;
            createPartial(a.left, instrs);
            if (!leftMostLongest && a.withPriority) {
                maxPriority++;
            }
            int firstJumpIndex = instrs.size();
            instrs.add(null);
            int secondSplitTarget = instrs.size();
            createPartial(a.right, instrs);
            if (!leftMostLongest && a.withPriority) {
                maxPriority++;
            }

            int finalJumpTarget = instrs.size();
            // TODO: not sure what this should be
            RegexInstr jump = RegexInstr.jump(finalJumpTarget, firstAlternativePriority);
            instrs.set(firstJumpIndex, jump);

            List<Integer> splitTargets = new ArrayList<>();
            if (instrs.get(firstSplitTarget).opcode == SPLIT) {
                for (var i : instrs.get(firstSplitTarget).splitTargets) {
                    splitTargets.add(i);
                }
            }
            else {
                splitTargets.add(firstSplitTarget);
            }
            if (secondSplitTarget < instrs.size() && instrs.get(secondSplitTarget).opcode == SPLIT) {
                for (var i : instrs.get(secondSplitTarget).splitTargets) {
                    splitTargets.add(i);
                }
            }
            else {
                splitTargets.add(secondSplitTarget);
            }
            int[] splitTargetsArray = new int[splitTargets.size()];
            for (var i = 0; i < splitTargets.size(); i++) {
                splitTargetsArray[i] = splitTargets.get(i);
            }
            RegexInstr split = RegexInstr.split(splitTargetsArray, firstAlternativePriority);
            instrs.set(splitIndex, split);
        }
        else if (ast instanceof CharRangeNode) {
            CharRange range = ((CharRangeNode) ast).range();
            RegexInstr newInstr = RegexInstr.charRange(range.getStart(), range.getEnd(), maxPriority);
            instrs.add(newInstr);
        }
        else if (ast instanceof LiteralNode) {
            String s = ((LiteralNode) ast).getLiteral();
            for (int i = 0; i < s.length(); i++) {
                RegexInstr newInstr = RegexInstr.charRange(s.charAt(i), s.charAt(i), maxPriority);
                instrs.add(newInstr);
            }
        }
        else {
            throw new IllegalStateException("Unhandled ast node type=" + ast.getClass().getSimpleName());
        }
    }

    /**
     * Appends a greedy {@code (body)*} loop. A body that cannot match the empty
     * string cannot take an empty iteration, so the JDK's empty-iteration rule
     * never applies and no cut (or iteration-start bookkeeping) is emitted. Only
     * nullable bodies get a loop id.
     */
    private void createGreedyStar(Node body, List<RegexInstr> instrs) {
        int splitIndex = instrs.size();
        int loopId = body.minLength() == 0 ? loopCounter++ : -1;
        instrs.add(null);
        createPartial(body, instrs);
        RegexInstr backJump = RegexInstr.jump(splitIndex, maxPriority);
        instrs.add(backJump);
        if (!leftMostLongest) {
            maxPriority++;
        }
        int postIndex = instrs.size();
        backJump.loopId = loopId;
        backJump.cutTarget = loopId >= 0 ? postIndex : -1;
        // Greedy prefers another iteration.
        var header = RegexInstr.split(new int[] {splitIndex + 1, postIndex}, maxPriority);
        header.loopId = loopId;
        instrs.set(splitIndex, header);
    }

    private void createLeftmostLongestStar(Node node, List<RegexInstr> instrs) {
        if (node.minLength() == 0) {
            // Go compiles a nullable X* as (X+)?, so an empty final iteration
            // cannot overwrite the captures of the preceding iteration.
            int splitIndex = instrs.size();
            instrs.add(null);
            int bodyStart = instrs.size();
            createLeftmostLongestPlus(node, instrs);
            int exit = instrs.size();
            instrs.set(splitIndex, RegexInstr.split(new int[]{bodyStart, exit}, maxPriority));
        }
        else {
            int splitIndex = instrs.size();
            instrs.add(null);
            int bodyStart = instrs.size();
            createPartial(node, instrs);
            instrs.add(RegexInstr.jump(splitIndex, maxPriority));
            int exit = instrs.size();
            instrs.set(splitIndex, RegexInstr.split(new int[]{bodyStart, exit}, maxPriority));
        }
    }

    private void createLeftmostLongestPlus(Node node, List<RegexInstr> instrs) {
        int bodyStart = instrs.size();
        createPartial(node, instrs);
        int splitIndex = instrs.size();
        instrs.add(null);
        int exit = instrs.size();
        instrs.set(splitIndex, RegexInstr.split(new int[]{bodyStart, exit}, maxPriority));
    }

    private void createLeftmostLongestCounted(CountedRepetition repetition, List<RegexInstr> instrs) {
        if (repetition.max == -1) {
            if (repetition.min == 0) {
                createLeftmostLongestStar(repetition.node, instrs);
            }
            else {
                for (int i = 0; i < repetition.min - 1; i++) {
                    createPartial(repetition.node, instrs);
                }
                createLeftmostLongestPlus(repetition.node, instrs);
            }
        }
        else {
            for (int i = 0; i < repetition.min; i++) {
                createPartial(repetition.node, instrs);
            }
            createLeftmostLongestOptionalCopies(repetition.node, repetition.max - repetition.min, instrs);
        }
    }

    private void createLeftmostLongestOptionalCopies(Node node, int count, List<RegexInstr> instrs) {
        if (count <= 0) {
            return;
        }
        int splitIndex = instrs.size();
        instrs.add(null);
        int bodyStart = instrs.size();
        createPartial(node, instrs);
        createLeftmostLongestOptionalCopies(node, count - 1, instrs);
        int exit = instrs.size();
        instrs.set(splitIndex, RegexInstr.split(new int[]{bodyStart, exit}, maxPriority));
    }

    int incrementPriority(int priority) {
        priority++;
        if (priority > maxPriority) {
            maxPriority = priority;
        }
        return priority;
    }
}
