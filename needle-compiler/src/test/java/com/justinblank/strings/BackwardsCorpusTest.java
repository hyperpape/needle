package com.justinblank.strings;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class BackwardsCorpusTest {

    @Test
    void corpusMatchesRecordedAndJdkSpans() throws Exception {
        List<RegexTestSpec> specs = new RegexTestSpecParser().readBackwardsTests();
        assertFalse(specs.isEmpty());
        List<String> failures = new ArrayList<>();
        int index = 0;
        for (var spec : specs) {
            int flags = spec.flags != null ? spec.flags.flags : 0;
            boolean leftmostLongest = (flags & Pattern.LEFTMOST_LONGEST) == Pattern.LEFTMOST_LONGEST;
            java.util.regex.Matcher jdkMatcher = null;
            if (!leftmostLongest) {
                var jdkPattern = java.util.regex.Pattern.compile(spec.pattern, flags);
                jdkMatcher = jdkPattern.matcher(spec.target);
                assertTrue(jdkMatcher.find(), "JDK found no match for '" + spec.pattern + "' against '" + spec.target + "'");
            }
            Pattern pattern = DFACompiler.compile(spec.pattern, "BackwardsCorpus" + index++, flags);
            Matcher matcher = pattern.matcher(spec.target);
            if (!matcher.find()) {
                failures.add("no match for '" + spec.pattern + "' against '" + spec.target + "'");
                continue;
            }
            if (matcher.start() != spec.start || matcher.end() != spec.end) {
                failures.add("span for '" + spec.pattern + "' against '" + spec.target + "': expected="
                        + spec.start + "," + spec.end + " actual=" + matcher.start() + "," + matcher.end());
            }
            if (jdkMatcher != null && (matcher.start() != jdkMatcher.start() || matcher.end() != jdkMatcher.end())) {
                failures.add("JDK divergence for '" + spec.pattern + "' against '" + spec.target + "': expected="
                        + jdkMatcher.start() + "," + jdkMatcher.end() + " actual=" + matcher.start() + "," + matcher.end());
            }
        }
        if (!failures.isEmpty()) {
            fail(String.join(System.lineSeparator(), failures));
        }
    }
}
