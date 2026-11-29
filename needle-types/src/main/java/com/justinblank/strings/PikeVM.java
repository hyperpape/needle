package com.justinblank.strings;

/**
 * A Pike VM: breadth-first NFA simulation over a capture-tagged instruction
 * program (see RegexInstrBuilder#createTaggedNFA), in which every thread carries
 * its own array of capture registers.
 *
 * <p>Thread priority follows instruction order: alternations prefer the left
 * branch and greedy repetition prefers another iteration, which yields the
 * JDK's leftmost-first submatch semantics. This is used only to extract
 * captures once the compiled DFA has established a match; boolean matching,
 * spans, and iteration stay on the DFA.</p>
 *
 * <p>This class only holds immutable program data, so a single instance can be
 * shared across matchers. All mutable state lives in the caller's
 * {@link CaptureScratch}.</p>
 */
class PikeVM implements CaptureMachine {

    private final RegexInstr[] prog;
    /** 2 * groupCount + 2 registers: slot 2k/2k+1 belong to group k, k >= 1; slots 0/1 the whole match. */
    private final int registerCount;
    /** Number of distinct open-ended loops; sizes per-thread iteration-start tracking. */
    private final int loopCount;
    private final int threadCapacity;
    private final int stackCapacity;
    /** Bits reserved for the packed {@code (pc, loopMask)} dedup key. */
    private final int maskBits;
    private final int dedupCapacity;
    /** For each instruction, the loop ids whose body contains it, in a fixed order used to compress the mask. */
    private final int[][] enclosingLoops;

    /** Above this many packed keys, the int-keyed sparse set costs more than the HashSet fallback. */
    private static final int MAX_DEDUP_CAPACITY = 1 << 16;

    PikeVM(RegexInstr[] prog) {
        this.prog = prog;
        this.registerCount = CapturePrograms.registerCount(prog);
        this.loopCount = CapturePrograms.loopCount(prog);
        // One thread per terminal instruction is the mask-free bound; the mask refinement can exceed it, so the
        // lists still grow on demand. Every epsilon edge is pushed at most once per (pc, mask), so the edge count
        // bounds the closure stack.
        int terminals = 0;
        int edges = 0;
        for (RegexInstr instr : prog) {
            if (instr.opcode == RegexInstr.Opcode.CHAR_RANGE || instr.opcode == RegexInstr.Opcode.MATCH) {
                terminals++;
            }
            edges += instr.opcode == RegexInstr.Opcode.SPLIT ? instr.splitTargets.length : 1;
        }
        this.threadCapacity = terminals;
        this.stackCapacity = edges;
        this.enclosingLoops = CapturePrograms.computeEnclosingLoops(prog, loopCount);
        int maxDepth = CapturePrograms.maxNestingDepth(enclosingLoops);
        // The dedup key is (pc, loop mask). Only loops whose body contains the pc can affect a thread there, so
        // compress the mask to those loops: the key space is prog.length << maxDepth, not prog.length << loopCount.
        // Many programs have many loops but shallow nesting, so this can be dramatically smaller. Fall back to a
        // long-keyed set if the packed key would still be too large.
        this.maskBits = maxDepth;
        int capacity = -1;
        if (maxDepth <= 16) {
            long size = ((long) prog.length) << maxDepth;
            if (size > 0 && size <= MAX_DEDUP_CAPACITY) {
                capacity = (int) size;
            }
        }
        this.dedupCapacity = capacity;
    }

    @Override
    public int registerCount() {
        return registerCount;
    }

    /**
     * Runs an anchored match of the whole region {@code [start, end)} against the
     * program, returning the capture registers or null if the region does not
     * fully match. Unset registers hold -1.
     */
    @Override
    public int[] matchAnchored(String s, int start, int end, CaptureScratch scratch) {
        return run(s, start, end, true, scratch);
    }

    private int[] run(String s, int start, int end, boolean requireEnd, CaptureScratch scratch) {
        // Threads are kept in preference order: alternations prefer the left branch and greedy repetition prefers
        // another iteration. The first MATCH thread seen is therefore the leftmost-first (JDK) match, which is why
        // there is no separate choice key to compare.
        scratch.prepareThreadBuffers(threadCapacity, stackCapacity);
        scratch.prepareLeftmostFirstDedup(maskBits, dedupCapacity);
        scratch.reset();
        CaptureScratch.ThreadList clist = scratch.current;
        CaptureScratch.ThreadList nlist = scratch.next;

        int[] regs = newRegisters();
        regs[0] = start;
        int[] freshIters = new int[loopCount];
        java.util.Arrays.fill(freshIters, -1);
        addThread(clist, start, 0, regs, freshIters, false, scratch);

        for (int pos = start; pos <= end; pos++) {
            for (int i = 0; i < clist.size; i++) {
                if (prog[clist.pcs[i]].opcode == RegexInstr.Opcode.MATCH) {
                    if (requireEnd && pos != end) {
                        // full-match semantics: the regex must consume everything
                        continue;
                    }
                    int[] caps = clist.caps[i];
                    int[] copy = new int[registerCount];
                    System.arraycopy(caps, 0, copy, 0, Math.min(caps.length, copy.length));
                    copy[1] = pos;
                    return copy;
                }
            }
            if (pos == end) {
                break;
            }
            char c = s.charAt(pos);
            scratch.clearNext();
            for (int i = 0; i < clist.size; i++) {
                int pc = clist.pcs[i];
                RegexInstr instr = prog[pc];
                if (instr.opcode == RegexInstr.Opcode.CHAR_RANGE
                        && instr.start <= c && c <= instr.end) {
                    addThread(nlist, pos + 1, pc + 1, clist.caps[i], clist.iters[i], true, scratch);
                }
                // MATCH threads are deliberately not carried forward
            }
            CaptureScratch.ThreadList temp = clist;
            clist = nlist;
            nlist = temp;
            nlist.clear();
        }
        return null;
    }

    /**
     * Follows epsilon instructions (SPLIT/JUMP/SAVE), adding terminal threads
     * (CHAR_RANGE or MATCH) to {@code list} in preference order. SPLIT targets
     * are explored first-to-last, so the order in which terminals are added is
     * the leftmost-first priority order.
     */
    private void addThread(CaptureScratch.ThreadList list, int sp, int pc, int[] caps, int[] iters,
                           boolean nextSet, CaptureScratch scratch) {
        scratch.ensureStackCapacity(1);
        int top = 0;
        scratch.stackPcs[top] = pc;
        scratch.stackCaps[top] = caps;
        scratch.stackIters[top] = iters;
        top++;
        while (top > 0) {
            top--;
            int current = (int) scratch.stackPcs[top];
            int[] currentCaps = scratch.stackCaps[top];
            int[] currentIters = scratch.stackIters[top];
            // Two threads at the same pc can differ in whether an enclosing loop's iteration started at this
            // position, which changes the empty-iteration cut below. The dedup key includes a mask of
            // (iters[l] == sp) for just the loops whose body contains this pc.
            long loopMask = 0;
            int[] enclosing = enclosingLoops[current];
            for (int j = 0; j < enclosing.length; j++) {
                if (currentIters[enclosing[j]] == sp) {
                    loopMask |= 1L << j;
                }
            }
            if (!scratch.markVisited(current, loopMask, nextSet)) {
                continue;
            }
            RegexInstr instr = prog[current];
            int pushes;
            if (instr.opcode == RegexInstr.Opcode.SPLIT) {
                pushes = instr.splitTargets.length;
            } else {
                pushes = 1;
            }
            scratch.ensureStackCapacity(top + pushes);
            if (instr.opcode == RegexInstr.Opcode.SPLIT) {
                // push in reverse so the first target is popped (and therefore expanded) first
                for (int t = instr.splitTargets.length - 1; t >= 0; t--) {
                    // each branch gets its own registers: a SAVE deeper in one
                    // branch must never leak into a sibling branch's history
                    int[] childCaps = new int[currentCaps.length];
                    System.arraycopy(currentCaps, 0, childCaps, 0, currentCaps.length);
                    int[] childIters = currentIters;
                    if (instr.loopId >= 0 && t == 0) {
                        // entering the loop body: record where this iteration began
                        childIters = new int[currentIters.length];
                        System.arraycopy(currentIters, 0, childIters, 0, currentIters.length);
                        childIters[instr.loopId] = sp;
                    }
                    scratch.stackPcs[top] = instr.splitTargets[t];
                    scratch.stackCaps[top] = childCaps;
                    scratch.stackIters[top] = childIters;
                    top++;
                }
            }
            else if (instr.opcode == RegexInstr.Opcode.JUMP) {
                // body-closing jump of an open-ended repetition: the JDK ends
                // the loop when the final iteration consumed no input
                int target = instr.jumpTarget;
                if (instr.cutTarget >= 0 && currentIters[instr.loopId] == sp) {
                    target = instr.cutTarget;
                }
                scratch.stackPcs[top] = target;
                scratch.stackCaps[top] = currentCaps;
                scratch.stackIters[top] = currentIters;
                top++;
            }
            else if (instr.opcode == RegexInstr.Opcode.SAVE) {
                // The array belongs to this branch (SPLIT gave every sibling its own copy), so the write can be
                // done in place rather than copying the whole register file.
                currentCaps[instr.jumpTarget] = sp;
                scratch.stackPcs[top] = current + 1;
                scratch.stackCaps[top] = currentCaps;
                scratch.stackIters[top] = currentIters;
                top++;
            }
            else {
                list.add(current, currentCaps, currentIters);
            }
        }
    }

    private int[] newRegisters() {
        int[] regs = new int[registerCount];
        java.util.Arrays.fill(regs, -1);
        return regs;
    }
}
