package com.justinblank.strings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(300)
class BackwardsDistanceTransducerTest {

    private static final AtomicInteger CLASS_COUNTER = new AtomicInteger();

    private static Pattern compile(String regex, int flags) {
        return DFACompiler.compile(regex, "BackwardsDistance" + CLASS_COUNTER.incrementAndGet(), flags);
    }

    private static void assertSameSpansAsJdk(String regex, String input, int flags) {
        Pattern pattern = compile(regex, flags);
        java.util.regex.Pattern jdkPattern = java.util.regex.Pattern.compile(regex, flags);
        Matcher matcher = pattern.matcher(input);
        java.util.regex.Matcher jdkMatcher = jdkPattern.matcher(input);
        while (jdkMatcher.find()) {
            assertTrue(matcher.find(), regex + " on \"" + input + "\": stopped before " + jdkMatcher.start() + "," + jdkMatcher.end());
            assertEquals(jdkMatcher.start(), matcher.start(), regex + " on \"" + input + "\": start");
            assertEquals(jdkMatcher.end(), matcher.end(), regex + " on \"" + input + "\": end");
        }
        assertFalse(matcher.find(), regex + " on \"" + input + "\": extra match " + matcher.start() + "," + matcher.end());
    }

    @ParameterizedTest
    @CsvSource({
            "abc|de, abcde",
            "abc|de, xxdeabc",
            "abc|de, a",
            "Sherlock|Holmes, xxSherlockHolmes",
            "Sherlock|Holmes, HolmesSherlock",
            "https?|ftps?|php, httphttpsftpsftpphp",
            "https?|ftps?|php, xxftp",
            "file=(https?|ftps?|php), file=httpfile=httpsfile=ftpsfile=ftpfile=php",
            "[a-z]{3}foo|[0-9]{4}bar, abcfoo1234barxxabcfoo",
            "[a-z]{3}foo|[0-9]{4}bar, 1234bar",
            "foo|headfoo, fooheadfooxfoo",
            "A|BA, BABA",
            "'a{1,4}', aaaaabaaaa",
            "'(A|B){1,2}', ABBA",
            "(ab|a)cd, xabcdacd",
            "a(bc|def), abcdef",
            "(abc|de), ABCde",
            "a|aa, aaaa",
            "'((AB)|(BA)){1,2}', AAABA",
            "'((AB)|(CD)){1,2}AB', AAAADABAB",
            "'[A-Za-z]{2,4}ing', testingxing",
            "abc.*xyz, abcxxxyzabcxyz",
            "[a-z]*bear(a+|(ab)+), xxbeara",
            "[a-z]*bear(a+|(ab)+), xbearab",
            "[a-z]*bear(a+|(ab)+), zzzbearabababab",
            "[a-z]*bear(a+|(ab)+), aaaaabearaaaaaa",
            "[a-z]*bear((ac)+|(ab)+), xxbearacac",
            "[a-z]*bear((ac)+|(ab)+), xbearabacab",
            "[a-z]*bear((ac)+|(ab)+), zzzbearabababacacac",
            "qar|qqxr|qqas|qbs|qqct|qyt|qqbu|qcu, xxqqxrqqasyy",
            "qar|qqxr|qqas|qbs|qqct|qyt|qqbu|qcu, qcuqqbert",
            "b.*\\da*, xxbzz1aa",
            "b.*\\da*, b1a",
            "'[abc][ce]*ed{1,3}', xxacedde",
            "'[abc][ce]*ed{1,3}', cced",
            "[cd][acd]\\w*\\d, ccd12",
            "c[ade]\\w*\\d, cade12"
    })
    void matchesJdk(String regex, String input) {
        assertSameSpansAsJdk(regex, input, 0);
    }

    @Test
    void caseInsensitiveSpans() {
        assertSameSpansAsJdk("(abc|de)", "xxABCde", 2);
        assertSameSpansAsJdk("(https?|ftps?|php)", "xxHtTpSs", 2);
    }

    @Test
    void reversedDfaDistancesAreDetermined() {
        DFA reversed = DFA.createDFA("kcolrehS|semloH");
        int[] distances = reversed.distancesToAccepting();
        assertEquals(7, distances[reversed.after("k").orElseThrow().getStateNumber()]);
        assertEquals(5, distances[reversed.after("s").orElseThrow().getStateNumber()]);
        assertEquals(-1, distances[reversed.getStateNumber()]);

        DFA fixed = DFA.createDFA("abc");
        assertEquals(3, fixed.distancesToAccepting()[fixed.getStateNumber()]);

        DFA ambiguous = DFA.createDFA("a|aa");
        assertEquals(-1, ambiguous.distancesToAccepting()[ambiguous.getStateNumber()]);
    }

    @Test
    void collapsesDiamondStatesInBackwardsTransducer() {
        DFA dfa = DFA.createDFA("dac|dbd|x");
        int before = dfa.statesCount();
        DFA transducer = dfa.buildBackwardsTransducer(dfa, 0);
        assertTrue(transducer.statesCount() < before);
        int[] distances = transducer.distancesToAccepting();
        assertEquals(2, distances[transducer.after("d").orElseThrow().getStateNumber()]);
        assertEquals(-1, distances[transducer.getStateNumber()]);
    }

    @Test
    void transducerKeepsOnlyRuntimeReachableStates() {
        var options = CompilerOptions.defaultOptions();
        DFA anywhere = DFACompiler.buildDFAs("anywhere|somewhere", options).reversedFindMethodSpec.dfa;
        assertEquals(3, anywhere.statesCount());
        assertEquals(5, anywhere.backwardsIndexOffset());

        DFA names = DFACompiler.buildDFAs("Sherlock|Holmes|Watson|Irene|Adler|John|Baker", options)
                .reversedFindMethodSpec.dfa;
        assertEquals(5, names.statesCount());
        DFA adversarial = DFACompiler.buildDFAs("qar|qqxr|qqas|qbs|qqct|qyt|qqbu|qcu", options)
                .reversedFindMethodSpec.dfa;
        assertEquals(4, adversarial.statesCount());
        DFA overlappingSuffix = DFACompiler.buildDFAs("[a-z]*bear((ac)+|(ab)+)", options)
                .reversedFindMethodSpec.dfa;
        assertEquals(3, overlappingSuffix.statesCount());

        DFA holmes = DFACompiler.buildDFAs("Holmes.{1,10}Watson|Watson.{1,10}Holmes", options)
                .reversedFindMethodSpec.dfa;
        assertEquals(5, holmes.backwardsIndexOffset());

        Class<?> matcherClass = compile("anywhere|somewhere", 0).matcher("").getClass();
        assertThrows(NoSuchMethodException.class,
                () -> matcherClass.getDeclaredMethod("wasAcceptedBackwards", int.class));
    }

    @Test
    void seekRerootPrunesStatesBeforeSeekSource() {
        var options = CompilerOptions.defaultOptions();
        DFA singleEdgeReroot = DFACompiler.buildDFAs("b.*\\da*", options).reversedFindMethodSpec.dfa;
        assertEquals(2, singleEdgeReroot.statesCount());

        DFA multiExitReroot = DFACompiler.buildDFAs("[abc][ce]*ed{1,3}", options).reversedFindMethodSpec.dfa;
        assertEquals(3, multiExitReroot.statesCount());

        DFA rangeExitReroot = DFACompiler.buildDFAs("[cd][acd]\\w*\\d", options).reversedFindMethodSpec.dfa;
        assertEquals(3, rangeExitReroot.statesCount());
    }

    @Test
    void outputCutSeekMatchesJdk() {
        String regex = "\\s[a-zA-Z]{0,12}ing\\s?";
        assertSameSpansAsJdk(regex, "xx ing yy", 0);
        assertSameSpansAsJdk(regex, "xx ing yy ing", 0);
        assertSameSpansAsJdk(regex, " ing x", 0);
        assertSameSpansAsJdk(regex, "  ing  ", 0);
        assertSameSpansAsJdk(regex, "x abcing y", 0);
        assertSameSpansAsJdk(regex, " abcdefghijkl", 0);
        assertSameSpansAsJdk(regex, " aaaaaaaaaaaain g", 0);
        assertSameSpansAsJdk(regex, "ing", 0);
        assertSameSpansAsJdk(regex, " inginging", 0);
    }

    @Test
    void discoversOutputCutSeekWithPositiveRemainingDistance() {
        var options = CompilerOptions.defaultOptions();
        DFA sherlock = DFACompiler.buildDFAs("Sherlock\\s\\w{1,20}ed", options)
                .reversedFindMethodSpec.dfa;
        BackwardsSeekPlan sherlockPlan = sherlock.backwardsSeekPlan();
        assertTrue(sherlockPlan != null && sherlockPlan.isOutputSeek());
        assertEquals(1, sherlockPlan.minimumOffset);
        assertEquals(8, sherlockPlan.outputDistance);
        assertEquals(2, sherlockPlan.seekRanges.size());

        DFA agency = DFACompiler.buildDFAs("the\\s\\w{1,20}\\sagency", options)
                .reversedFindMethodSpec.dfa;
        BackwardsSeekPlan agencyPlan = agency.backwardsSeekPlan();
        assertTrue(agencyPlan != null && agencyPlan.isOutputSeek());
        assertEquals(2, agencyPlan.minimumOffset);
        assertEquals(3, agencyPlan.outputDistance);

        DFA names = DFACompiler.buildDFAs("([Ss]herlock)|([Hh]olmes)", options)
                .reversedFindMethodSpec.dfa;
        BackwardsSeekPlan namesPlan = names.backwardsSeekPlan();
        assertTrue(namesPlan != null && namesPlan.isOutputSeek());
        assertEquals(4, namesPlan.minimumOffset);
        assertEquals(1, namesPlan.outputDistance);
        assertEquals(2, namesPlan.seekRanges.size());
    }

    @Test
    void discoversOutputCutSeekForLeadingCharacterClass() {
        DFA dfa = DFACompiler.buildDFAs("\\s[a-zA-Z]{0,12}ing\\s?", CompilerOptions.defaultOptions())
                .reversedFindMethodSpec.dfa;
        BackwardsSeekPlan plan = dfa.backwardsSeekPlan();
        assertTrue(plan != null && plan.isOutputSeek());
        assertEquals(3, plan.minimumOffset);
        assertEquals(0, plan.outputDistance);
        assertEquals(2, plan.seekRanges.size());
        assertTrue(plan.seekRanges.get(0).inRange('\t'));
        assertTrue(plan.seekRanges.get(0).inRange('\r'));
        assertTrue(plan.seekRanges.get(1).inRange(' '));
    }

    @Test
    void suffixSearchDfaIsPrunedToStatesReachableAfterSuffix() {
        DFA suffixDfa = DFACompiler.buildDFAs("\\s+[Ss]herlock", CompilerOptions.defaultOptions())
                .suffixSearchFindMethodSpec.dfa;
        assertTrue(suffixDfa.isBackwardsSuffixRooted());
        assertEquals(3, suffixDfa.statesCount());
    }

    @Test
    void emitsBackwardsDistanceTableInsteadOfTailLiteralConstants() throws Exception {
        Pattern pattern = compile("Sherlock|Holmes", 0);
        Class<?> matcherClass = pattern.matcher("").getClass();
        assertTrue(matcherClass.getDeclaredField("BACKWARDS_DISTANCE").getType() == int[].class);
    }

    @Test
    void searchStartingMidCandidateRejectsEarlierLongerMatch() {
        Pattern pattern = compile("A|BA", 0);
        var matcher = pattern.matcher("BA");
        assertTrue(matcher.find(1, 2));
        assertEquals(1, matcher.start());
        assertEquals(2, matcher.end());

        Pattern quoted = compile("foo|headfoo", 0);
        var quotedMatcher = quoted.matcher("headfoo");
        assertTrue(quotedMatcher.find(4, 7));
        assertEquals(4, quotedMatcher.start());
        assertEquals(7, quotedMatcher.end());
    }
}
