package com.justinblank.strings;

import com.justinblank.strings.RegexAST.Node;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Differential tests: the bounded backtracker must report exactly the captures the Pike VM reports for every match
 * span the compiled DFA produces.
 */
public class BoundedBacktrackerTest {

    @Test
    void backtrackerAgreesWithPikeVMOnCaptureCorpus() throws Exception {
        List<CaptureTestSpec> specs = new RegexTestSpecParser().readCaptureTests();
        List<String> failures = new ArrayList<>();
        int compared = 0;
        for (CaptureTestSpec spec : specs) {
            int flags = spec.flags != null ? spec.flags.flags : 0;
            if ((flags & Pattern.LEFTMOST_LONGEST) == Pattern.LEFTMOST_LONGEST) {
                // The backtracker is only used for leftmost-first captures.
                continue;
            }
            Comparison comparison = compareMachines(spec.pattern, spec.target, spec.start, spec.end, flags);
            if (comparison == null) {
                continue;
            }
            compared++;
            if (comparison.failure != null) {
                failures.add(comparison.failure);
            }
        }
        assertTrue(compared > 0, "no cases exercised");
        if (!failures.isEmpty()) {
            for (String failure : failures) {
                System.err.println(failure);
            }
            fail("Backtracker diverged from PikeVM in " + failures.size() + " cases");
        }
    }

    @Test
    void backtrackerAgreesOnRepeatedAndNestedGroups() {
        String[][] cases = {
                {"(\\d+)-(\\d+)", "12-34"},
                {"((ab)+)", "ababab"},
                {"(A|AB)(A|BA)", "ABA"},
                {"(A*)(A*)", "AAAA"},
                {"(a|b)*b", "ababb"},
                {"((a)(b))", "ab"},
                {"(a*)*", "aaa"},
                {"(a|ab)(c|bc)", "abc"},
                {"((a*)|(a*))*", "aaa"},
                {"(\\w+)(\\s+(\\w+))?", "hello world"},
                {"(x)?y", "y"},
                {"(a)?(b)?(c)?", "abc"},
                {"((a)?b)*", "abab"},
                {"(a|aa)*", "aaaa"},
                {"((a)|(b))+", "abba"},
        };
        for (String[] c : cases) {
            String regex = c[0];
            String input = c[1];
            Pattern pattern = DFACompiler.compile(regex, "BacktrackerCase" + Math.abs(regex.hashCode()));
            Matcher matcher = pattern.matcher(input);
            if (!matcher.find()) {
                continue;
            }
            Comparison comparison = compareMachines(regex, input, matcher.start(), matcher.end(), 0);
            if (comparison != null) {
                assertNull(comparison.failure, comparison.failure);
            }
        }
    }

    /**
     * Returns null when the case cannot be exercised (unsupported syntax or a span the backtracker rejects),
     * otherwise the outcome of comparing the two machines.
     */
    private static Comparison compareMachines(String regex, String input, int start, int end, int flags) {
        Node node;
        try {
            node = RegexParser.parse(regex, flags);
        } catch (PatternException e) {
            return null;
        }
        RegexInstr[] program = RegexInstrBuilder.createTaggedNFA(node);
        BoundedBacktracker backtracker = new BoundedBacktracker(program);
        if (backtracker.maxSpanLength() < 0 || end - start > backtracker.maxSpanLength()) {
            return null;
        }
        CaptureMachine pike = new PikeVM(program);
        CaptureScratch pikeScratch = new CaptureScratch();
        CaptureScratch backtrackerScratch = new CaptureScratch();
        int[] expected = pike.matchAnchored(input, start, end, pikeScratch);
        int[] actual = backtracker.matchAnchored(input, start, end, backtrackerScratch);
        if (expected == null && actual == null) {
            return new Comparison(null);
        }
        if (expected == null || actual == null) {
            return new Comparison("Null mismatch for '" + regex + "' vs '" + input + "': pike=" + describe(expected)
                    + ", backtracker=" + describe(actual));
        }
        if (!Arrays.equals(expected, actual)) {
            return new Comparison("Capture mismatch for '" + regex + "' vs '" + input + "' [" + start + "," + end
                    + "): pike=" + describe(expected) + ", backtracker=" + describe(actual));
        }
        return new Comparison(null);
    }

    private static String describe(int[] caps) {
        return caps == null ? "null" : Arrays.toString(caps);
    }

    private static final class Comparison {
        final String failure;

        Comparison(String failure) {
            this.failure = failure;
        }
    }
}
