package com.justinblank.strings;

import java.util.Arrays;

/**
 * Leftmost-longest capture extraction over a SAVE-tagged instruction program
 * built by {@link RegexInstrBuilder#createLeftmostLongestTaggedNFA}.
 *
 * <p>This is a separate policy from {@link PikeVM}. Threads are kept in
 * priority order and deduplicated by program counter, and the captures of the
 * first thread to reach MATCH at the already-known end of the match are used.
 * Unlike the leftmost-first Pike VM there is no choice key and no explicit
 * empty-iteration cut; the program encodes greedy/longest behavior in its
 * control flow, so an empty final iteration cannot overwrite the captures of
 * the preceding iteration.</p>
 *
 * <p>The submatch policy matches RE2/Go's {@code Longest} mode. In particular,
 * a nullable alternative that could have participated in an earlier empty
 * iteration is left unset, which differs from glibc's {@code regexec} in that
 * corner.</p>
 *
 * <p>This class only holds immutable program data, so a single instance can be
 * shared across matchers. All mutable state lives in the caller's
 * {@link CaptureScratch}.</p>
 */
class LeftmostLongestPikeVM implements CaptureMachine {

    private final RegexInstr[] prog;
    private final int registerCount;
    private final int threadCapacity;
    private final int stackCapacity;

    LeftmostLongestPikeVM(RegexInstr[] prog) {
        this.prog = prog;
        int maxSlot = -1;
        for (RegexInstr instr : prog) {
            if (instr.opcode == RegexInstr.Opcode.SAVE && instr.jumpTarget > maxSlot) {
                maxSlot = instr.jumpTarget;
            }
        }
        this.registerCount = Math.max(maxSlot, 1) + 1;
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
    }

    @Override
    public int registerCount() {
        return registerCount;
    }

    @Override
    public int[] matchAnchored(String s, int start, int end, CaptureScratch scratch) {
        // This VM dedups by program counter via CaptureScratch#visitedArray, so it does not use the packed
        // (pc, mask) sparse-set dedup.
        scratch.prepareThreadBuffers(threadCapacity, stackCapacity);
        scratch.reset();
        CaptureScratch.ThreadList clist = scratch.current;
        CaptureScratch.ThreadList nlist = scratch.next;
        boolean[] added = scratch.visitedArray(prog.length);

        int[] regs = new int[registerCount];
        Arrays.fill(regs, -1);
        regs[0] = start;
        addThread(clist, start, 0, regs, added, scratch);

        for (int pos = start; pos <= end; pos++) {
            for (int i = 0; i < clist.size; i++) {
                if (prog[clist.pcs[i]].opcode == RegexInstr.Opcode.MATCH && pos == end) {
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
            nlist.clear();
            Arrays.fill(added, false);
            for (int i = 0; i < clist.size; i++) {
                int pc = clist.pcs[i];
                RegexInstr instr = prog[pc];
                if (instr.opcode == RegexInstr.Opcode.CHAR_RANGE && instr.start <= c && c <= instr.end) {
                    addThread(nlist, pos + 1, pc + 1, clist.caps[i], added, scratch);
                }
            }
            CaptureScratch.ThreadList temp = clist;
            clist = nlist;
            nlist = temp;
        }
        return null;
    }

    /**
     * Follows epsilon instructions and adds the first reachable terminal
     * instruction per program counter. Deduplicating by pc (rather than by a
     * choice key) is what makes the first/higher-priority path win, matching
     * RE2/Go longest-match disambiguation.
     */
    private void addThread(CaptureScratch.ThreadList list, int sp, int pc, int[] caps, boolean[] added,
                           CaptureScratch scratch) {
        scratch.ensureStackCapacity(1);
        int top = 0;
        scratch.stackPcs[top] = pc;
        scratch.stackCaps[top] = caps;
        top++;

        while (top > 0) {
            top--;
            int current = (int) scratch.stackPcs[top];
            int[] currentCaps = scratch.stackCaps[top];
            if (added[current]) {
                continue;
            }
            added[current] = true;

            RegexInstr instr = prog[current];
            switch (instr.opcode) {
                case SPLIT: {
                    int n = instr.splitTargets.length;
                    scratch.ensureStackCapacity(top + n);
                    // Push in reverse so the first/preferred target is expanded first.
                    for (int t = n - 1; t >= 0; t--) {
                        int[] childCaps = new int[currentCaps.length];
                        System.arraycopy(currentCaps, 0, childCaps, 0, currentCaps.length);
                        scratch.stackPcs[top] = instr.splitTargets[t];
                        scratch.stackCaps[top] = childCaps;
                        top++;
                    }
                    break;
                }
                case JUMP: {
                    scratch.ensureStackCapacity(top + 1);
                    scratch.stackPcs[top] = instr.jumpTarget;
                    scratch.stackCaps[top] = currentCaps;
                    top++;
                    break;
                }
                case SAVE: {
                    int[] saved = new int[currentCaps.length];
                    System.arraycopy(currentCaps, 0, saved, 0, currentCaps.length);
                    saved[instr.jumpTarget] = sp;
                    scratch.ensureStackCapacity(top + 1);
                    scratch.stackPcs[top] = current + 1;
                    scratch.stackCaps[top] = saved;
                    top++;
                    break;
                }
                case CHAR_RANGE:
                case MATCH:
                    list.add(current, currentCaps, null);
                    break;
                default:
                    throw new IllegalStateException("Unhandled opcode: " + instr.opcode);
            }
        }
    }
}
