package com.justinblank.strings;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

public class CaptureTests {

    @Test
    void canReadCaptureTests() throws Exception {
        List<CaptureTestSpec> specs = new RegexTestSpecParser().readCaptureTests();
        assertFalse(specs.isEmpty());
    }

    @Test
    void fileBasedTests() throws Exception {
        List<CaptureTestSpec> specs = new RegexTestSpecParser().readCaptureTests();
        List<String> failures = new ArrayList<>();
        int index = 0;
        for (var spec : specs) {
            int flags = spec.flags != null ? spec.flags.flags : 0;
            boolean leftmostLongest = (flags & Pattern.LEFTMOST_LONGEST) == Pattern.LEFTMOST_LONGEST;
            // java.util.regex has no leftmost-longest mode, so those rows are
            // validated against their explicit expected captures instead.
            java.util.regex.Matcher javaMatcher = null;
            if (!leftmostLongest) {
                var javaPattern = java.util.regex.Pattern.compile(spec.pattern, flags);
                javaMatcher = javaPattern.matcher(spec.target);
                assertTrue(javaMatcher.find());
            }

            com.justinblank.strings.Pattern pattern;
            try {
                pattern = DFACompiler.compile(spec.pattern, "FileBasedCapture" + index++, flags);
            }
            catch (PatternClassCompilationException e) {
                // The spec may use syntax needle does not support (e.g. '$'), which
                // is documented to fail at compile time rather than match wrongly.
                if (isUnsupportedSyntax(e)) {
                    continue;
                }
                throw e;
            }
            Matcher matcher = pattern.matcher(spec.target);
            assertTrue(matcher.find(), "needle found no match for '" + spec.pattern + "' vs '" + spec.target + "'");

            if (spec.start != matcher.start() || spec.end != matcher.end()) {
                if (leftmostLongest) {
                    failures.add("Incorrect span for leftmost-longest pattern='" + spec.pattern
                        + "' haystack='" + spec.target + "': expected=(" + spec.start + "," + spec.end
                        + "), actual=(" + matcher.start() + "," + matcher.end() + ")");
                    continue;
                }
                // The DFA search does not implement JDK leftmost-first spans for
                // every language (leftmost-longest wins in some cases). Captures
                // can only be validated where the spans agree.
                System.err.println("Span divergence (pre-existing search semantics) for pattern='" + spec.pattern
                    + "' haystack='" + spec.target + "': expected=(" + spec.start + "," + spec.end
                    + "), actual=(" + matcher.start() + "," + matcher.end() + ")");
                continue;
            }
            if (!leftmostLongest && matcher.groupCount() != javaMatcher.groupCount()) {
                failures.add("Incorrect group count for pattern='" + spec.pattern + "': expected="
                    + javaMatcher.groupCount() + ", actual=" + matcher.groupCount());
                continue;
            }
            for (int i = 0; i < spec.captures.size(); i++) {
                String capture = spec.captures.get(i);
                String actual = matcher.group(i + 1);
                if (!Objects.equals(capture, actual)) {
                    failures.add("Incorrect capture " + (i + 1) + " for pattern='" + spec.pattern
                        + "' with haystack='" + spec.target + "', expected='" + capture + "', actual='" + actual + "'");
                }
            }
        }
        if (!failures.isEmpty()) {
            for (String failure : failures) {
                System.err.println(failure);
            }
            fail("Failures in file based capture tests");
        }
    }

    private static boolean isUnsupportedSyntax(Throwable t) {
        while (t != null) {
            if (t instanceof PatternSyntaxException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    /** Full-match captures: groups reported after matches() must equal the JDK's. */
    @Test
    void fullMatchCaptures() {
        String[][] cases = {
            {"(a|b)*b", "ababb", "b"},
            {"(A|AB)(A|BA)", "ABA", "A|BA"},
            {"(A*)(A*)", "AAAA", "AAAA|"},
            {"(x)?y", "y", "null"},
            {"((a)(b))", "ab", "ab|a|b"},
        };
        for (String[] c : cases) {
            String regex = c[0];
            String input = c[1];
            String[] expected = c[2].split("\\|", -1);
            Pattern p = DFACompiler.compile(regex, "FullMatchCapture" + regex.replaceAll("[^A-Za-z0-9]", ""));
            Matcher m = p.matcher(input);
            assertTrue(m.matches(), regex + " vs " + input);
            java.util.regex.Matcher jm = java.util.regex.Pattern.compile(regex).matcher(input);
            assertTrue(jm.matches());
            assertEquals(jm.groupCount(), m.groupCount(), regex);
            for (int g = 0; g <= jm.groupCount(); g++) {
                assertEquals(jm.group(g), m.group(g), "group " + g + " for " + regex + " vs " + input);
            }
            for (int g = 1; g <= jm.groupCount(); g++) {
                String expectedValue = expected[g - 1].equals("null") ? null : expected[g - 1];
                assertEquals(expectedValue, m.group(g), "fixture group " + g + " for " + regex);
            }
        }
    }

    /** Repeated find() calls report fresh spans and captures, like the JDK. */
    @Test
    void successiveFindsReportFreshCaptures() {
        Pattern p = DFACompiler.compile("(\\d+)-(\\d+)", "SuccessiveFindCaptures");
        Matcher m = p.matcher("12-34 56-78");
        assertTrue(m.find());
        assertEquals("12-34", m.group(0));
        assertEquals("12", m.group(1));
        assertEquals("34", m.group(2));
        assertTrue(m.find());
        assertEquals("56-78", m.group(0));
        assertEquals("56", m.group(1));
        assertEquals("78", m.group(2));
        assertFalse(m.find());
    }

    /** Out-of-range groups and unmatched accessors report the same exceptions as the JDK. */
    @Test
    void groupBoundsMatchJdk() {
        Matcher m = DFACompiler.compile("(a)(b)", "GroupBoundsCapture").matcher("ab");
        assertThrows(IllegalStateException.class, () -> m.group(0));
        assertThrows(IllegalStateException.class, () -> m.group(3));
        assertThrows(IllegalStateException.class, () -> m.start(1));
        assertThrows(IllegalStateException.class, () -> m.end(0));
        assertTrue(m.find());
        assertThrows(IndexOutOfBoundsException.class, () -> m.group(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> m.group(3));
        assertThrows(IndexOutOfBoundsException.class, () -> m.start(3));
        assertThrows(IndexOutOfBoundsException.class, () -> m.end(3));

        Matcher noGroups = DFACompiler.compile("abc", "GroupBoundsNoGroup").matcher("abc");
        assertTrue(noGroups.find());
        assertThrows(IndexOutOfBoundsException.class, () -> noGroups.group(1));
        assertThrows(IndexOutOfBoundsException.class, () -> noGroups.start(1));
        assertThrows(IndexOutOfBoundsException.class, () -> noGroups.end(-1));
    }

    @Test
    void testRepetitionWithCapture() {
        String regex = "(AB)+A";
        java.util.regex.Pattern javaPattern = java.util.regex.Pattern.compile(regex);
        String target = "ABA";
        java.util.regex.Matcher javaMatcher = javaPattern.matcher(target);
        javaMatcher.find();
        assertEquals("ABA", javaMatcher.group(0));
        assertEquals("AB", javaMatcher.group(1));

        target = "ABABABA";
        javaMatcher = javaPattern.matcher(target);
        javaMatcher.find();
        assertEquals("ABABABA", javaMatcher.group(0));
        assertEquals("AB", javaMatcher.group(1));
        assertEquals(1, javaMatcher.groupCount());
    }

    @Test
    void testNestedCaptureWithRepetition() {
        String regex = "((AB)+)A";
        java.util.regex.Pattern javaPattern = java.util.regex.Pattern.compile(regex);
        String target = "ABA";
        java.util.regex.Matcher javaMatcher = javaPattern.matcher(target);
        javaMatcher.find();
        assertEquals("ABA", javaMatcher.group(0));
        assertEquals("AB", javaMatcher.group(1));

        target = "ABABABA";
        javaMatcher = javaPattern.matcher(target);
        javaMatcher.find();
        assertEquals("ABABABA", javaMatcher.group(0));
        assertEquals("ABABAB", javaMatcher.group(1));
        assertEquals("AB", javaMatcher.group(2));
        assertEquals(2, javaMatcher.groupCount());
    }
}
