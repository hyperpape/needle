package com.justinblank.strings;

/**
 * A capture-aware simulation over a SAVE-tagged instruction program. The
 * matcher's span comes from the compiled DFA; the machine only recovers the
 * group boundaries inside that span.
 */
interface CaptureMachine {

    /** 2 * groupCount + 2 registers: slots 0/1 are the whole match, 2k/2k+1 group k. */
    int registerCount();

    /**
     * Runs an anchored match of {@code [start, end)} and returns the capture
     * registers, or null if the region does not fully match. Unset registers
     * hold -1. The scratch buffers are owned by the calling matcher.
     */
    int[] matchAnchored(String s, int start, int end, CaptureScratch scratch);

    /**
     * Largest match span this machine accepts, or {@link Integer#MAX_VALUE} when it has no span bound. Callers
     * fall back to another machine for longer spans.
     */
    default int maxSpanLength() {
        return Integer.MAX_VALUE;
    }
}
