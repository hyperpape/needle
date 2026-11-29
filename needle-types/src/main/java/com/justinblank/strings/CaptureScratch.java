package com.justinblank.strings;

import com.justinblank.util.SparseSet;

import java.util.Arrays;

/**
 * Reusable capture-extraction scratch state for a single matcher.
 *
 * <p>Owned by the matcher, so no shared mutable state, synchronization, or thread-local storage is needed. The
 * machine definitions that use it are immutable and shareable. Buffers are allocated only by the machine that
 * actually runs, so a backtracker search never pays for the Pike VM's buffers.</p>
 */
final class CaptureScratch {

    // Pike VM buffers, allocated lazily by prepareThreadBuffers/prepareLeftmostFirstDedup.
    ThreadList current;
    ThreadList next;
    LongSet currentAdded;
    LongSet nextAdded;
    /**
     * Fast-path dedup keyed by {@code (pc << maskBits) | loopMask}. Null when the packed key would not fit in an
     * int (or would make the set too large), in which case the {@link LongSet} fields above are used instead.
     */
    SparseSet currentVisited;
    SparseSet nextVisited;
    /** Number of bits in the compressed loop mask (the loop nesting depth at the deepest instruction). */
    int maskBits;

    long[] stackPcs;
    int[][] stackCaps;
    int[][] stackIters;
    /** Program-counter dedup used by {@link LeftmostLongestPikeVM}, allocated on demand. */
    boolean[] visited;

    /** Bounded backtracker working registers, loop iteration starts, visited bitset, and frame stack. */
    int[] backtrackCaps;
    int[] backtrackIters;
    long[] backtrackVisited;
    int[] backtrackFrameKind;
    int[] backtrackFrameA;
    int[] backtrackFrameB;
    int backtrackStackSize;

    /**
     * Allocates the Pike VM thread lists and epsilon-closure stack on first use. Idempotent, so the same scratch is
     * reused across searches.
     */
    void prepareThreadBuffers(int threadCapacity, int stackCapacity) {
        if (current != null) {
            return;
        }
        current = new ThreadList(threadCapacity);
        next = new ThreadList(threadCapacity);
        int length = Math.max(stackCapacity, 1);
        stackPcs = new long[length];
        stackCaps = new int[length][];
        stackIters = new int[length][];
    }

    /**
     * Allocates the leftmost-first Pike VM's {@code (pc, loopMask)} dedup set. A negative {@code dedupCapacity}
     * selects the long-keyed fallback set.
     */
    void prepareLeftmostFirstDedup(int maskBits, int dedupCapacity) {
        if (currentVisited != null || currentAdded != null) {
            return;
        }
        this.maskBits = maskBits;
        if (dedupCapacity >= 0) {
            currentVisited = new SparseSet(dedupCapacity);
            nextVisited = new SparseSet(dedupCapacity);
        }
        else {
            currentAdded = new LongSet();
            nextAdded = new LongSet();
        }
    }

    /** Marks {@code (pc, loopMask)} visited for the current or next thread set; false if already present. */
    boolean markVisited(int pc, long loopMask, boolean nextSet) {
        if (currentVisited != null) {
            int key = (pc << maskBits) | (int) loopMask;
            return nextSet ? nextVisited.add(key) : currentVisited.add(key);
        }
        long key = ((long) pc << maskBits) | loopMask;
        return nextSet ? nextAdded.add(key) : currentAdded.add(key);
    }

    void clearNext() {
        if (currentVisited != null) {
            nextVisited.clear();
        }
        else {
            nextAdded.clear();
        }
    }

    void reset() {
        if (current != null) {
            current.clear();
            next.clear();
        }
        if (currentVisited != null) {
            currentVisited.clear();
            nextVisited.clear();
        }
        else if (currentAdded != null) {
            currentAdded.clear();
            nextAdded.clear();
        }
    }

    void ensureStackCapacity(int capacity) {
        if (capacity <= stackPcs.length) {
            return;
        }
        int length = Math.max(capacity, stackPcs.length * 2);
        stackPcs = Arrays.copyOf(stackPcs, length);
        stackCaps = Arrays.copyOf(stackCaps, length);
        stackIters = Arrays.copyOf(stackIters, length);
    }

    long[] backtrackVisited(int words) {
        if (backtrackVisited == null || backtrackVisited.length < words) {
            backtrackVisited = new long[Math.max(words, 1)];
        }
        return backtrackVisited;
    }

    int[] backtrackCaps(int length) {
        if (backtrackCaps == null || backtrackCaps.length < length) {
            backtrackCaps = new int[length];
        }
        return backtrackCaps;
    }

    int[] backtrackIters(int length) {
        if (backtrackIters == null || backtrackIters.length < length) {
            backtrackIters = new int[length];
        }
        return backtrackIters;
    }

    void ensureBacktrackStack(int capacity) {
        if (backtrackFrameKind == null) {
            int length = Math.max(capacity, 8);
            backtrackFrameKind = new int[length];
            backtrackFrameA = new int[length];
            backtrackFrameB = new int[length];
        } else if (capacity > backtrackFrameKind.length) {
            int length = Math.max(capacity, backtrackFrameKind.length * 2);
            backtrackFrameKind = Arrays.copyOf(backtrackFrameKind, length);
            backtrackFrameA = Arrays.copyOf(backtrackFrameA, length);
            backtrackFrameB = Arrays.copyOf(backtrackFrameB, length);
        }
    }

    boolean[] visitedArray(int size) {
        if (visited == null || visited.length < size) {
            visited = new boolean[size];
        }
        return visited;
    }

    /** Active threads, one entry per {@code (pc, iteration mask)} produced by an epsilon closure. */
    static final class ThreadList {

        int[] pcs;
        int[][] caps;
        int[][] iters;
        int size;

        ThreadList(int capacity) {
            int length = Math.max(capacity, 1);
            pcs = new int[length];
            caps = new int[length][];
            iters = new int[length][];
        }

        void clear() {
            size = 0;
        }

        void add(int pc, int[] caps, int[] iters) {
            if (size == pcs.length) {
                int length = Math.max(size * 2, 1);
                pcs = Arrays.copyOf(pcs, length);
                this.caps = Arrays.copyOf(this.caps, length);
                this.iters = Arrays.copyOf(this.iters, length);
            }
            pcs[size] = pc;
            this.caps[size] = caps;
            this.iters[size] = iters;
            size++;
        }
    }
}
