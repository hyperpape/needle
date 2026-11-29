package com.justinblank.strings;

import java.util.Arrays;

/**
 * A reusable open-addressed set of non-negative longs, used as the fallback dedup structure when a
 * {@code (pc, loopMask)} key does not fit the int-keyed sparse set.
 *
 * <p>Linear probing with a power-of-two table and a load factor of one half. {@link #clear()} is O(1): a generation
 * stamp marks live slots, so nothing has to be zeroed between positions.</p>
 */
final class LongSet {

    private long[] keys;
    private int[] generations;
    private int generation;
    private int size;
    private int threshold;

    LongSet() {
        keys = new long[16];
        generations = new int[16];
        generation = 1;
        threshold = keys.length >> 1;
    }

    /** Adds {@code key}; returns true if it was not already present. */
    boolean add(long key) {
        int mask = keys.length - 1;
        int i = hash(key) & mask;
        while (generations[i] == generation) {
            if (keys[i] == key) {
                return false;
            }
            i = (i + 1) & mask;
        }
        keys[i] = key;
        generations[i] = generation;
        if (++size > threshold) {
            grow();
        }
        return true;
    }

    void clear() {
        generation++;
        if (generation == 0) {
            Arrays.fill(generations, 0);
            generation = 1;
        }
        size = 0;
    }

    private void grow() {
        long[] oldKeys = keys;
        int[] oldGenerations = generations;
        int newLength = keys.length << 1;
        keys = new long[newLength];
        generations = new int[newLength];
        threshold = newLength >> 1;
        int mask = newLength - 1;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldGenerations[i] == generation) {
                long key = oldKeys[i];
                int j = hash(key) & mask;
                while (generations[j] == generation) {
                    j = (j + 1) & mask;
                }
                keys[j] = key;
                generations[j] = generation;
            }
        }
    }

    private static int hash(long key) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h >>> 32);
    }
}
