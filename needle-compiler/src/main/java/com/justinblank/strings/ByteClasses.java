package com.justinblank.strings;

import java.util.Arrays;
import java.util.Objects;

class ByteClasses {

    static byte CATCHALL_INVALID = -1;

    final byte[] ranges;
    final byte catchAll;

    final int byteClassCount;

    public ByteClasses(byte[] ranges, byte catchAll, int byteClassCount) {
        this.ranges = ranges;
        this.catchAll = catchAll;
        this.byteClassCount = byteClassCount;
    }

    /**
     * Whether this partition is at least as fine as {@code other}, meaning every class here is contained in one
     * class of {@code other}. A finer partition is valid for a DFA whose own partition is {@code other}.
     */
    boolean isRefinementOf(ByteClasses other) {
        if (byteClassCount < other.byteClassCount) {
            return false;
        }
        int[] mapping = new int[byteClassCount];
        Arrays.fill(mapping, -1);
        for (int i = 0; i <= DFA.MAX_CHAR_FOR_BYTECLASSES; i++) {
            int fine = ranges[i] & 0xFF;
            int coarse = other.ranges[i] & 0xFF;
            if (mapping[fine] == -1) {
                mapping[fine] = coarse;
            } else if (mapping[fine] != coarse) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ByteClasses that = (ByteClasses) o;
        return catchAll == that.catchAll && byteClassCount == that.byteClassCount && Arrays.equals(ranges, that.ranges);
    }

    @Override
    public int hashCode() {
        return Objects.hash(Arrays.hashCode(ranges), catchAll, byteClassCount);
    }
}
