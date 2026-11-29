package com.justinblank.strings;

import java.util.Arrays;

/**
 * A bounded backtracking capture machine over the same SAVE-tagged program as
 * {@link PikeVM}.
 *
 * <p>Alternatives are explored depth-first in preference order and the first
 * MATCH over the known match span is returned, so captures come out
 * leftmost-first like the Pike VM. Captures are written in place and undone by
 * restore frames on backtrack, which avoids the Pike VM's per-SPLIT register
 * copies.</p>
 *
 * <p>To avoid exponential blowup every {@code (pc, position, enclosing-loop
 * mask)} triple is visited at most once per search, bounding the work at
 * {@code O(program * span)} just like the Pike VM. The visited set costs one
 * bit per triple, so this machine is only used when the match span fits
 * {@link #maxSpanLength()}; callers fall back to the Pike VM for longer spans.
 * The span is already known to match (the DFA produced it), so the machine only
 * recovers group boundaries and never has to discover the match itself.</p>
 *
 * <p>{@link #maxSpanLength()} is a worst-case <em>memory</em> bound, not an
 * estimate of when this machine is faster than the Pike VM: it is exactly the
 * span at which the visited bitset fills {@link #MAX_VISITED_BITS}. It caps the
 * worst case, but near that cap this machine can be slower than the Pike VM.</p>
 */
final class BoundedBacktracker implements CaptureMachine {

    /**
     * Capacity of the visited bitset, in bits (256 KiB). One bit is reserved per
     * {@code (pc, mask, position)} triple, so this bounds worst-case memory and,
     * incidentally, worst-case work. It is not a speed threshold. 256 KiB
     * matches the default in rust-regex's bounded backtracker.
     */
    private static final int MAX_VISITED_BITS = 256 * (1 << 10) * 8;
    private static final int MAX_NESTING = 16;

    private static final int FRAME_STEP = 0;
    private static final int FRAME_RESTORE_CAPTURE = 1;
    private static final int FRAME_RESTORE_ITER = 2;

    private final RegexInstr[] prog;
    private final int registerCount;
    private final int loopCount;
    /** For each instruction, the loops whose body contains it, in mask-bit order. */
    private final int[][] enclosingLoops;
    private final int maskBits;
    /** Number of packed (pc, mask) keys, or -1 when the program is too large to bound. */
    private final int configCount;
    /**
     * Longest span whose visited bitset fits {@link #MAX_VISITED_BITS}, i.e. {@code MAX_VISITED_BITS / configCount - 1},
     * or -1 when the program cannot be bounded at all. A worst-case memory bound, not a speed heuristic.
     */
    private final int maxSpanLength;

    BoundedBacktracker(RegexInstr[] prog) {
        this.prog = prog;
        this.registerCount = CapturePrograms.registerCount(prog);
        this.loopCount = CapturePrograms.loopCount(prog);
        this.enclosingLoops = CapturePrograms.computeEnclosingLoops(prog, loopCount);
        int depth = CapturePrograms.maxNestingDepth(enclosingLoops);
        long configs = depth <= MAX_NESTING ? ((long) prog.length) << depth : -1;
        if (configs <= 0 || configs > MAX_VISITED_BITS) {
            this.maskBits = -1;
            this.configCount = -1;
            this.maxSpanLength = -1;
        } else {
            this.maskBits = depth;
            this.configCount = (int) configs;
            this.maxSpanLength = (int) (MAX_VISITED_BITS / configs) - 1;
        }
    }

    @Override
    public int registerCount() {
        return registerCount;
    }

    @Override
    public int maxSpanLength() {
        return maxSpanLength;
    }

    @Override
    public int[] matchAnchored(String s, int start, int end, CaptureScratch scratch) {
        if (maxSpanLength < 0) {
            throw new IllegalStateException("Bounded backtracker cannot represent this program");
        }
        int span = end - start;
        if (span > maxSpanLength) {
            throw new IllegalArgumentException("Span " + span + " exceeds bounded backtracker capacity");
        }

        int stride = span + 1;
        int words = (configCount * stride + 63) >>> 6;
        long[] visited = scratch.backtrackVisited(words);
        Arrays.fill(visited, 0, words, 0L);

        int[] caps = scratch.backtrackCaps(registerCount);
        Arrays.fill(caps, 0, registerCount, -1);
        caps[0] = start;
        int[] iters = scratch.backtrackIters(loopCount);
        Arrays.fill(iters, 0, loopCount, -1);

        scratch.backtrackStackSize = 0;
        pushStep(scratch, 0, start);

        while (scratch.backtrackStackSize > 0) {
            int frame = --scratch.backtrackStackSize;
            switch (scratch.backtrackFrameKind[frame]) {
                case FRAME_STEP: {
                    if (step(s, start, end, stride, visited, scratch,
                            scratch.backtrackFrameA[frame], scratch.backtrackFrameB[frame])) {
                        int[] result = new int[registerCount];
                        System.arraycopy(caps, 0, result, 0, registerCount);
                        result[1] = end;
                        return result;
                    }
                    break;
                }
                case FRAME_RESTORE_CAPTURE:
                    caps[scratch.backtrackFrameA[frame]] = scratch.backtrackFrameB[frame];
                    break;
                default:
                    iters[scratch.backtrackFrameA[frame]] = scratch.backtrackFrameB[frame];
                    break;
            }
        }
        return null;
    }

    /**
     * Runs the backtracking step from {@code (pc, pos)} until it advances a character, fails, or reaches MATCH,
     * pushing the untaken alternatives and the capture/iteration restores that backtracking must undo.
     *
     * @return true when MATCH is reached at the end of the span
     */
    private boolean step(String s, int start, int end, int stride, long[] visited, CaptureScratch scratch,
                         int pc, int pos) {
        int[] caps = scratch.backtrackCaps;
        int[] iters = scratch.backtrackIters;
        while (true) {
            int[] loops = enclosingLoops[pc];
            int mask = 0;
            for (int j = 0; j < loops.length; j++) {
                if (iters[loops[j]] == pos) {
                    mask |= 1 << j;
                }
            }
            int bitIndex = ((pc << maskBits) | mask) * stride + (pos - start);
            int word = bitIndex >>> 6;
            long bit = 1L << bitIndex;
            if ((visited[word] & bit) != 0) {
                return false;
            }
            visited[word] |= bit;

            RegexInstr instr = prog[pc];
            switch (instr.opcode) {
                case CHAR_RANGE: {
                    if (pos >= end) {
                        return false;
                    }
                    char c = s.charAt(pos);
                    if (instr.start > c || c > instr.end) {
                        return false;
                    }
                    pc++;
                    pos++;
                    break;
                }
                case JUMP: {
                    int target = instr.jumpTarget;
                    if (instr.cutTarget >= 0 && iters[instr.loopId] == pos) {
                        target = instr.cutTarget;
                    }
                    pc = target;
                    break;
                }
                case SAVE: {
                    pushRestoreCapture(scratch, instr.jumpTarget, caps[instr.jumpTarget]);
                    caps[instr.jumpTarget] = pos;
                    pc++;
                    break;
                }
                case SPLIT: {
                    int[] targets = instr.splitTargets;
                    // Push in reverse so the preferred target ends up on top of the stack.
                    for (int t = targets.length - 1; t >= 1; t--) {
                        pushStep(scratch, targets[t], pos);
                    }
                    if (instr.loopId >= 0) {
                        // Entering the loop body records where this iteration started, so an empty iteration can be
                        // cut at the body-closing JUMP. The restore frame sits under the body's own frames and above
                        // the exits, so backtracking restores before trying an exit.
                        pushRestoreIter(scratch, instr.loopId, iters[instr.loopId]);
                        iters[instr.loopId] = pos;
                    }
                    pc = targets[0];
                    break;
                }
                case MATCH:
                    return pos == end;
                default:
                    throw new IllegalStateException("Unhandled opcode: " + instr.opcode);
            }
        }
    }

    private static void pushStep(CaptureScratch scratch, int pc, int pos) {
        scratch.ensureBacktrackStack(scratch.backtrackStackSize + 1);
        int frame = scratch.backtrackStackSize++;
        scratch.backtrackFrameKind[frame] = FRAME_STEP;
        scratch.backtrackFrameA[frame] = pc;
        scratch.backtrackFrameB[frame] = pos;
    }

    private static void pushRestoreCapture(CaptureScratch scratch, int slot, int oldValue) {
        scratch.ensureBacktrackStack(scratch.backtrackStackSize + 1);
        int frame = scratch.backtrackStackSize++;
        scratch.backtrackFrameKind[frame] = FRAME_RESTORE_CAPTURE;
        scratch.backtrackFrameA[frame] = slot;
        scratch.backtrackFrameB[frame] = oldValue;
    }

    private static void pushRestoreIter(CaptureScratch scratch, int loopId, int oldValue) {
        scratch.ensureBacktrackStack(scratch.backtrackStackSize + 1);
        int frame = scratch.backtrackStackSize++;
        scratch.backtrackFrameKind[frame] = FRAME_RESTORE_ITER;
        scratch.backtrackFrameA[frame] = loopId;
        scratch.backtrackFrameB[frame] = oldValue;
    }
}
