package com.justinblank.strings;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class LongSetTest {

    @Test
    void addReportsNewKeys() {
        LongSet set = new LongSet();
        assertTrue(set.add(1));
        assertTrue(set.add(2));
        assertFalse(set.add(1));
        assertFalse(set.add(2));
        assertTrue(set.add(3));
    }

    @Test
    void clearRemovesEverything() {
        LongSet set = new LongSet();
        set.add(1);
        set.add(2);
        set.clear();
        assertTrue(set.add(1));
        assertTrue(set.add(2));
        set.clear();
        assertTrue(set.add(1));
    }

    @Test
    void growsUnderLoad() {
        LongSet set = new LongSet();
        for (long i = 0; i < 10000; i++) {
            assertTrue(set.add(i), "unexpected duplicate " + i);
        }
        for (long i = 0; i < 10000; i++) {
            assertFalse(set.add(i), "missing " + i);
        }
    }

    @Test
    void matchesHashSet() {
        LongSet set = new LongSet();
        HashSet<Long> reference = new HashSet<>();
        Random random = new Random(0);
        for (int i = 0; i < 200000; i++) {
            long key = random.nextInt(500);
            assertEquals(reference.add(key), set.add(key), "key " + key + " at step " + i);
            if (random.nextInt(500) == 0) {
                reference.clear();
                set.clear();
            }
        }
    }

    @Test
    void handlesPackedKeysFromThePikeVM() {
        LongSet set = new LongSet();
        for (long pc = 0; pc < 200; pc++) {
            for (long mask = 0; mask < 1 << 10; mask++) {
                long key = (pc << 40) | mask;
                assertTrue(set.add(key), "unexpected duplicate pc=" + pc + " mask=" + mask);
            }
        }
    }
}
