package com.justinblank.strings;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The capture machines are immutable and shared, but they are built lazily on
 * first use. They must be built once per generated pattern, not once per
 * matcher, so a benchmark that creates a matcher per invocation measures
 * matching rather than one-time initialization.
 */
class CaptureInitializationTest {

    private static final int MATCHERS = 500;

    @Test
    void captureMachinesAreBuiltOncePerPattern() throws Exception {
        // These stay on the capture machine; a pattern with all-static offsets builds no machine at all.
        // Leftmost-first: the bounded backtracker handles them, so it must be present and stable.
        assertSharedAcrossMatchers("((a*)|(a*))*", "aaaa", "CaptureInitOptional", 0, true);
        // Leftmost-longest disables the backtracker, forcing the PikeVM path.
        assertSharedAcrossMatchers("((a*)|(a*))*", "aaaa", "CaptureInitLeftmostLongest", Pattern.LEFTMOST_LONGEST, false);
    }

    @Test
    void directPlanResolvesWithoutAMachine() throws Exception {
        // Disjoint alphabets prove each boundary, so the plan resolves the groups and no machine is built.
        assertPlan("(A*)(B*)(C*)D", "AAABBBCCCD", "CaptureInitDirectPlan", "directPlan");
        assertPlan("X(A*)(B*)(C*)", "XAAABBBCCC", "CaptureInitDirectPlanPrefix", "directPlan");
    }

    @Test
    void suffixPlanResolvesWithoutAMachine() throws Exception {
        // Unbounded fields with ambiguous delimiters are resolved by the backward field DP.
        assertPlan("([a-z]+)/([a-z/]+)/([a-z/]*)", "a/b/c/d", "CaptureInitSuffixPlan", "suffixPlan");
    }

    private static void assertPlan(String regex, String input, String className, String planField) throws Exception {
        Pattern pattern = DFACompiler.compile(regex, className);
        Matcher matcher = pattern.matcher(input);
        assertTrue(matcher.matches(), regex);
        matcher.group(1);
        Object support = field(matcher, "captureSupport");
        assertNotNull(field(support, planField), "no " + planField + " for " + regex);
        assertNull(field(support, "machine"), "PikeVM built for " + regex);
        assertNull(field(support, "backtracker"), "backtracker built for " + regex);
    }

    @Test
    void groupLessPatternsShareTheEmptySupport() throws Exception {
        assertSame(CaptureSupport.empty(), CaptureSupport.create(0, null, null, null, null, false));
        Pattern pattern = DFACompiler.compile("[0-9]+", "CaptureInitEmptySupport");
        Matcher matcher = pattern.matcher("123");
        assertTrue(matcher.matches());
        assertSame(CaptureSupport.empty(), field(matcher, "captureSupport"));
        assertEquals(0, matcher.groupCount());
        assertEquals("123", matcher.group(0));
    }

    private static void assertSharedAcrossMatchers(String regex, String input, String className, int flags,
                                                   boolean expectBacktracker) throws Exception {
        Pattern pattern = DFACompiler.compile(regex, className, flags);
        Object firstMachine = null;
        Object firstBacktracker = null;
        for (int i = 0; i < MATCHERS; i++) {
            Matcher matcher = pattern.matcher(input);
            assertTrue(matcher.find(), regex);
            matcher.group(1);
            Object support = field(matcher, "captureSupport");
            if (i == 0) {
                firstMachine = field(support, "machine");
                firstBacktracker = field(support, "backtracker");
            }
            assertSame(firstMachine, field(support, "machine"), "PikeVM rebuilt between matchers for " + regex);
            assertSame(firstBacktracker, field(support, "backtracker"),
                    "bounded backtracker rebuilt between matchers for " + regex);
        }
        if (expectBacktracker) {
            assertNotNull(firstBacktracker, "bounded backtracker was never initialized for " + regex);
        }
        else {
            assertNotNull(firstMachine, "PikeVM was never initialized for " + regex);
        }
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            }
            catch (NoSuchFieldException e) {
                // keep walking up the hierarchy
            }
        }
        throw new NoSuchFieldException(name + " not found on " + target.getClass());
    }
}
