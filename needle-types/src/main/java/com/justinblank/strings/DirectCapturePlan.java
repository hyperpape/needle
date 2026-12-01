package com.justinblank.strings;

/**
 * Resolves captures from boundaries proven at compile time, inside a match span
 * already found by the DFA. Registers zero and one are the span boundaries;
 * other registers are scratch. The plan only copies proven positions, scans for
 * a boundary character or literal, and tests guards, so it never simulates the
 * pattern.
 *
 * <p>Produced by {@code DirectCapturePlanBuilder} and {@code
 * SuffixCapturePlanBuilder}. Operands are 32-bit ints; positions are a register
 * index followed by a signed offset.</p>
 */
final class DirectCapturePlan {
    static final int COPY = 0;
    static final int SCAN = 1;
    static final int SKIP_IF_EMPTY = 2;
    static final int SKIP_UNLESS_LENGTH = 3;
    static final int SKIP_IF_LITERAL = 4;
    static final int SKIP_UNLESS_LITERAL = 5;
    static final int NTH = 6;
    static final int LAST = 7;

    /** Index or scan result is just past the match, not at it. */
    static final int AFTER = 1;

    private final int temporaryCount;
    private final int[] code;
    private final String[] literals;

    DirectCapturePlan(int temporaryCount, int[] code, String[] literals) {
        this.temporaryCount = temporaryCount;
        this.code = code;
        this.literals = literals;
    }

    /**
     * Writes the resolved spans into {@code groups}, whose layout is
     * {@code [matchStart, matchEnd, group1Start, group1End, ...]}. Registers zero
     * and one are the match boundaries and are already in {@code groups[0..1]}.
     */
    void resolve(String input, int[] groups) {
        int[] temporary = temporaryCount == 0 ? null : new int[temporaryCount];
        int pc = 0;
        while (pc < code.length) {
            int op = code[pc++];
            switch (op) {
                case COPY: {
                    int from = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    groups[code[pc++]] = from;
                    break;
                }
                case SCAN: {
                    int from = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    int to = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    int dest = code[pc++];
                    int count = code[pc++];
                    temporary[dest - 2] = findBoundary(input, from, to, pc, count);
                    pc += count;
                    break;
                }
                case NTH: {
                    int anchor = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    String literal = literals[code[pc++]];
                    int occurrence = code[pc++];
                    int flags = code[pc++];
                    int dest = code[pc++];
                    temporary[dest - 2] = nth(input, literal, anchor, occurrence, flags);
                    break;
                }
                case LAST: {
                    int before = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    String literal = literals[code[pc++]];
                    int flags = code[pc++];
                    int dest = code[pc++];
                    temporary[dest - 2] = last(input, literal, before, flags);
                    break;
                }
                case SKIP_IF_EMPTY: {
                    int from = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    int to = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    pc = from == to ? code[pc] : pc + 1;
                    break;
                }
                case SKIP_UNLESS_LENGTH: {
                    int from = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    int to = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    int length = code[pc++];
                    pc = to - from != length ? code[pc] : pc + 1;
                    break;
                }
                case SKIP_IF_LITERAL:
                case SKIP_UNLESS_LITERAL: {
                    int from = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    int to = position(code[pc], groups, temporary) + code[pc + 1];
                    pc += 2;
                    String literal = literals[code[pc++]];
                    boolean found = literal.length() == to - from && input.startsWith(literal, from);
                    pc = found == (op == SKIP_IF_LITERAL) ? code[pc] : pc + 1;
                    break;
                }
                default:
                    throw new IllegalStateException("Invalid direct capture operation");
            }
        }
    }

    private static int position(int register, int[] groups, int[] temporary) {
        return register < 2 ? groups[register] : temporary[register - 2];
    }

    /** The position of the {@code occurrence}-th {@code literal} at or after {@code from}, or -1. */
    private static int nth(String input, String literal, int from, int occurrence, int flags) {
        int at = from - 1;
        for (int k = 0; k < occurrence; k++) {
            at = input.indexOf(literal, at + 1);
            if (at < 0) {
                return -1;
            }
        }
        return (flags & AFTER) != 0 ? at + literal.length() : at;
    }

    /** The position of the last {@code literal} at or before {@code before}, or -1. */
    private static int last(String input, String literal, int before, int flags) {
        int at = input.lastIndexOf(literal, before - 1);
        if (at < 0) {
            return -1;
        }
        return (flags & AFTER) != 0 ? at + literal.length() : at;
    }

    private int findBoundary(String input, int from, int to, int ranges, int count) {
        if (count == 1) {
            int low = code[ranges] >>> 16;
            int high = (char) code[ranges];
            while (from < to) {
                char c = input.charAt(from);
                if (low <= c && c <= high) {
                    break;
                }
                from++;
            }
            return from;
        }
        while (from < to && !contains(input.charAt(from), ranges, count)) {
            from++;
        }
        return from;
    }

    private boolean contains(char c, int ranges, int count) {
        int lo = ranges;
        int hi = ranges + count;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int range = code[mid];
            if (c < (range >>> 16)) {
                hi = mid;
            }
            else if (c > (char) range) {
                lo = mid + 1;
            }
            else {
                return true;
            }
        }
        return false;
    }
}
