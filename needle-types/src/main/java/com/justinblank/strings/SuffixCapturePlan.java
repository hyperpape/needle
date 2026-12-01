package com.justinblank.strings;

import java.util.BitSet;

/**
 * Resolves greedy character fields separated by literals, where a delimiter can
 * also occur inside a field. A backward pass records, per field, the positions a
 * delimiter can sit at so that the remainder of the concatenation still
 * resolves; a forward pass then takes the latest feasible split for each field,
 * matching leftmost-first greediness.
 *
 * <p>Encoded by {@code SuffixCapturePlanBuilder} as
 * {@code [fieldCount, (group, minimum, rangeCount, ranges..., delimiterLength, delimiter...)*]}.</p>
 */
final class SuffixCapturePlan {

    private final Field[] fields;

    private SuffixCapturePlan(Field[] fields) {
        this.fields = fields;
    }

    static SuffixCapturePlan decode(int[] encoded) {
        Field[] fields = new Field[encoded[0]];
        int i = 1;
        for (int f = 0; f < fields.length; f++) {
            int group = encoded[i++];
            int minimum = encoded[i++];
            char[] ranges = new char[2 * encoded[i++]];
            for (int j = 0; j < ranges.length; j++) {
                ranges[j] = (char) encoded[i++];
            }
            char[] delimiter = new char[encoded[i++]];
            for (int j = 0; j < delimiter.length; j++) {
                delimiter[j] = (char) encoded[i++];
            }
            fields[f] = new Field(group, minimum, ranges, new String(delimiter));
        }
        return new SuffixCapturePlan(fields);
    }

    void resolve(String input, int start, int end, int[] offsets) {
        int length = end - start;
        BitSet[] ends = new BitSet[fields.length];
        BitSet starts = new BitSet();
        starts.set(length);
        for (int i = fields.length - 1; i >= 0; i--) {
            Field field = fields[i];
            BitSet suffixStarts = starts;
            starts = new BitSet();
            ends[i] = new BitSet();

            // At p, furthest is the latest usable delimiter reachable through this field's alphabet.
            // A field can start at p exactly when that delimiter leaves its minimum width.
            int furthest = -1;
            int delimiterLength = field.delimiter.length();
            for (int p = length; p >= 0; p--) {
                if (p < length && !field.accepts(input.charAt(start + p))) {
                    furthest = -1;
                }
                if (p <= length - delimiterLength && suffixStarts.get(p + delimiterLength)
                        && input.startsWith(field.delimiter, start + p)) {
                    ends[i].set(p);
                    if (furthest < 0) {
                        furthest = p;
                    }
                }
                if (furthest - p >= field.minimum && furthest >= 0) {
                    starts.set(p);
                }
            }
        }
        int p = 0;
        for (int i = 0; i < fields.length; i++) {
            Field field = fields[i];
            int limit = p;
            while (limit < length && field.accepts(input.charAt(start + limit))) {
                limit++;
            }
            int split = ends[i].previousSetBit(limit);
            if (split < p || split - p < field.minimum) {
                throw new IllegalStateException("Match span has no feasible field delimiter");
            }
            if (field.group > 0) {
                offsets[2 * field.group] = start + p;
                offsets[2 * field.group + 1] = start + split;
            }
            p = split + field.delimiter.length();
        }
    }

    private static final class Field {
        final int group;
        final int minimum;
        final char[] ranges;
        final String delimiter;

        Field(int group, int minimum, char[] ranges, String delimiter) {
            this.group = group;
            this.minimum = minimum;
            this.ranges = ranges;
            this.delimiter = delimiter;
        }

        boolean accepts(char c) {
            for (int i = 0; i < ranges.length; i += 2) {
                if (c < ranges[i]) {
                    return false;
                }
                if (c <= ranges[i + 1]) {
                    return true;
                }
            }
            return false;
        }
    }
}
