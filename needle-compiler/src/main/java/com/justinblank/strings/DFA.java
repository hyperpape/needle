package com.justinblank.strings;

import com.justinblank.strings.RegexAST.Node;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.stream.Collectors;

/**
 * A representation of a DFA. While this class supports matches and search methods which are helpful for testing, the
 * actual implementation of matching is not efficient, and generally exhibits poor performance. In practice, this class
 * is used just for constructing the class files that implement each DFA.
 */
class DFA {

    public static final int MAX_CHAR_FOR_BYTECLASSES = 65535;
    private boolean accepting;
    private int stateNumber;
    private DFA root;
    // Only populated on the root
    private List<DFA> states;
    private int[] cachedBackwardsDistances;
    private int backwardsIndexOffset;
    private boolean backwardsSuffixRooted;
    private BackwardsSeekPlan backwardsSeekPlan;
    private List<Pair<CharRange, DFA>> transitions = new ArrayList<>();

    static DFA root(boolean accepting) {
        return new DFA(true, accepting, 0);
    }

    private DFA(boolean root, boolean accepting, int stateNumber) {
        if (root) {
            this.root = this;
            this.states = new ArrayList<>();
            this.states.add(this);
        }
        this.accepting = accepting;
        this.stateNumber = stateNumber;
    }

    protected DFA(DFA root, boolean accepting, int stateNumber) {
        if (root == null) {
            throw new IllegalArgumentException("Cannot create DFA with null root");
        }
        this.root = root;
        this.accepting = accepting;
        this.stateNumber = stateNumber;
        this.root.states.add(this);
    }

    public static DFA createDFA(String regex) {
        return createDFA(regex, ConversionMode.BASIC, 0); // TODO: this needs revisited
    }

    static DFA createDFA(String regex, ConversionMode mode, int flags) {
        Node node = RegexParser.parse(regex, flags);
        try {
            NFA nfa = new NFA(RegexInstrBuilder.createNFA(node));
            return NFAToDFACompiler.compile(nfa, mode);
        } catch (Exception e) {
            throw new RuntimeException("Failed to create dfa from string '" + regex + "'", e);
        }
    }

    // TODO: This method really should be reworked--sorting on every insert is a huge waste, even if it's small relative to the cost of creating a Java class.
    protected void addTransition(CharRange charRange, DFA dfa) {
        assert !charRange.isEmpty() : "cannot add an epsilon transition to a DFA";
        boolean added = false;
        for (int i = 0; i < transitions.size(); i++) {
            Pair<CharRange, DFA> existingTransition = transitions.get(i);
            if (existingTransition.getLeft().equals(charRange)) {
                return;
            } else if (existingTransition.getLeft().getEnd() + 1 == charRange.getStart()) {
                if (existingTransition.getRight().equals(dfa)) {
                    transitions.set(i, Pair.of(CharRange.of(existingTransition.getLeft().getStart(), charRange.getEnd()), dfa));
                    added = true;
                    break;
                }
            }
        }
        if (!added) {
            transitions.add(Pair.of(charRange, dfa));
            // we trust that our character ranges don't overlap
            transitions.sort(Comparator.comparingInt(p -> p.getLeft().getStart()));
        }
    }

    protected List<Pair<CharRange, DFA>> getTransitions() {
        return transitions;
    }

    protected boolean isAccepting() {
        return accepting;
    }

    protected boolean isTerminal() {
        return transitions.isEmpty();
    }

    protected DFA transition(char c) {
        for (Pair<CharRange, DFA> transition : transitions) {
            if (transition.getLeft().inRange(c)) {
                return transition.getRight();
            }
        }
        return null;
    }

    public boolean matches(String s) {
        int length = s.length();
        DFA current = this;
        for (int i = 0; i < length; i++) {
            char c = s.charAt(i);
            current = current.transition(c);
            if (current == null) {
                return false;
            }
        }
        return current.accepting;
    }

    public MatchResult search(String s) {
        // In order to match, we need to know the earliest index we could start from to reach a given state
        int[] stateStarts = initSearchStateArray();
        int[] newStateStarts = null;
        // the starting index of a successful match. May be set multiple times, but can only ever decrease.
        int matchStart = Integer.MAX_VALUE;
        // the final index of a successful match. May be set multiple times, but should only ever increase.
        int matchEnd = Integer.MIN_VALUE;
        if (accepting) {
            matchStart = 0;
            matchEnd = 0;
        }
        for (int i = 0; i < s.length(); i++) {
            if (i == 0) {
                newStateStarts = initSearchStateArray();
            } else {
                clearSearchStateArray(newStateStarts);
            }
            char c = s.charAt(i);
            int earliestCurrentStart = Integer.MAX_VALUE;
            for (int j = 0; j < stateStarts.length; j++) {
                int stateStart = stateStarts[j];
                // We consider states that are live, but ignore those which started later than the best match we've seen
                boolean shouldConsider = stateStart > -1 && stateStart <= matchStart;
                // We also always consider the initial state when we haven't yet seen a match
                shouldConsider |= j == 0 && matchStart == Integer.MAX_VALUE;
                if (shouldConsider) {
                    DFA dfa = states.get(j);
                    DFA found = dfa.transition(c);
                    if (found != null) {
                        int foundStateNumber = found.stateNumber;
                        if (newStateStarts[foundStateNumber] == -1 ||
                                newStateStarts[foundStateNumber] > stateStarts[foundStateNumber]) {
                            if (i == 0) {
                                stateStart = 0;
                            } else if (dfa.stateNumber == 0) {
                                stateStart = i;
                            }
                            newStateStarts[foundStateNumber] = stateStart;
                            earliestCurrentStart = Math.min(earliestCurrentStart, stateStart);
                            if (found.accepting) {
                                int newMatchStart = newStateStarts[foundStateNumber];
                                if (newMatchStart <= matchStart) {
                                    matchStart = newMatchStart;
                                    matchEnd = i + 1;
                                }
                            }
                        }
                    }
                }
            }
            if (earliestCurrentStart > matchStart) {
                return new MatchResult(true, matchStart, matchEnd);
            }
            // Swap arrays, to avoid repeatedly allocating
            int[] tmp = stateStarts;
            stateStarts = newStateStarts;
            newStateStarts = tmp;
        }
        if (matchStart == Integer.MAX_VALUE) {
            return MatchResult.FAILURE;
        } else {
            return new MatchResult(true, matchStart, matchEnd);
        }
    }

    private int[] initSearchStateArray() {
        int[] stateStarts = new int[states.size()];
        clearSearchStateArray(stateStarts);
        return stateStarts;
    }

    private void clearSearchStateArray(int[] stateStarts) {
        Arrays.fill(stateStarts, -1);
    }

    public int statesCount() {
        return states.size();
    }

    public List<DFA> allStates() {
        return new ArrayList<>(states);
    }

    protected Set<DFA> acceptingStates() {
        var accepting = new HashSet<DFA>();
        for (var state : states) {
            if (state.isAccepting()) {
                accepting.add(state);
            }
        }
        return accepting;
    }

    protected boolean hasSelfTransition() {
        for (Pair<CharRange, DFA> transition : transitions) {
            if (transition.getRight() == this) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get a chain of states that must be passed through, starting with a given state
     *
     * @return a non-null, possibly empty list of states that must be passed through in order--does not contain the
     * starting state
     */
    List<DFA> chain() {
        var chain = new LinkedHashSet<DFA>();
        var next = this;
        while (true) {

            if (next.isAccepting()) {
                break;
            } else if (next.transitions.size() == 1) {
                var newNext = next.transitions.get(0).getRight();
                if (chain.contains(newNext)) {
                    break;
                } else {
                    if (next != this) {
                        chain.add(newNext);
                    }
                    next = newNext;
                }
            } else {
                Set<DFA> followers = new HashSet<>();
                for (var transition : transitions) {
                    followers.add(transition.getRight());
                }
                if (followers.size() != 1) {
                    break;
                }
                var newNext = followers.iterator().next();
                if (next != this) {
                    chain.add(newNext);
                }
                next = newNext;
            }
        }
        return new ArrayList<>(chain);
    }

    Map<Integer, Offset> calculateOffsets(Factorization factorization) {
        var map = new HashMap<Integer, Offset>();
        var seen = new HashSet<Integer>();
        for (var state : states) {
            if (shouldCalculateOffset(factorization, seen, state)) {
                var offset = state.calculateOffset();
                offset.ifPresent(o -> {
                    seen.addAll(o.passedStates);
                    map.put(state.stateNumber, o);
                });
            }

        }
        return map;
    }

    /**
     * Determine if we'll want to calculate offsets for a dfa state
     * <p>
     * This code is very preliminary--need to find a better way to represent the entire issue of considering offsets.
     * <p>
     * Normally, in a dfa like "abcd", we want to calculate offsets for the root state, but not the state after "a", as
     * it's "covered" by the previous offset (there is no point in checking multiple offsets that "look ahead at the
     * same place").
     * <p>
     * However, in a dfa like "the [Cc]rown" the initial state has an offset of 9 characters, pointing to the 'n'.
     * In spite of that, we want to calculate an offset after the ' ' character, as we'll consume the initial prefix
     * "the ", then consider looking ahead 5 characters for the 'n' character.
     *
     * @param factorization the DFA's factorization
     * @param passed        the set of states that are passed by some other offset
     * @param state         the state in question
     * @return whether to calculate offsets for the state
     */
    private boolean shouldCalculateOffset(Factorization factorization, Set<Integer> passed, DFA state) {
        if (!passed.contains(state.stateNumber)) {
            return true;
        }
        if (factorization != null) {
            return factorization.getSharedPrefix().flatMap(this::after).map((postPrefixState) -> postPrefixState == state).orElse(false);
        }
        return false;
    }

    Optional<Offset> calculateOffset() {
        var passedStates = new HashSet<Integer>();
        var count = -1;
        var next = this;

        CharRange currentCharRange = null;
        var currentCount = 0;
        var currentPassed = new HashSet<Integer>();
        // TODO: handle case where offset is resolved to . or similarly permissive character range: checking that is
        //  not useful
        while (true) {
            var choosable = true;
            if (passedStates.contains(next) || next.hasSelfTransition() || next.transitions.size() == 0 ||
                    next.isAccepting()) {
                break;
            }
            if (next.transitions.size() != 1) {
                // TODO: this line is more restrictive than it has to be, e.g. "(ab)|(cd)efg won't pass
                if (!next.allTransitionsLeadToSameState()) {
                    break;
                }
                choosable = false;
            }
            passedStates.add(next.stateNumber);

            var transition = next.transitions.get(0);
            next = transition.getRight();
            count++;
            if (choosable) {
                currentCharRange = transition.getLeft();
                currentCount = count;
                currentPassed = new HashSet<>(passedStates);
            }
        }

        if (currentCount > 0) {
            return Optional.of(new Offset(currentCount, currentPassed, currentCharRange));
        } else {
            return Optional.empty();
        }
    }

    boolean allTransitionsLeadToSameState() {
        for (int i = 0; i < transitions.size() - 1; i++) {
            if (transitions.get(i).getRight() != transitions.get(i + 1).getRight()) {
                return false;
            }
        }
        return true;
    }

    boolean allForwardTransitionsLeadToSameState() {
        var forwardTransitions = getTransitionsLeavingZeroState();
        for (var i = 0; i < forwardTransitions.size() - 1; i++) {
            if (forwardTransitions.get(i).getRight() != forwardTransitions.get(i + 1).getRight()) {
                return false;
            }
        }
        return true;
    }

    Optional<Set<Character>> firstStateCharacters() {
        // Otherwise, we'll trigger this method for a*
        if (states.size() == 1) {
            return Optional.empty();
        }
        Set<Character> characters = new HashSet<>();
        for (var transition : getTransitions()) {
            if (transition.getLeft().getStart() != transition.getLeft().getEnd()) {
                // A range transition means characters outside the single-char set can also start a match, so no
                // single starting character can be searched for
                return Optional.empty();
            }
            characters.add(transition.getLeft().getStart());
        }
        return Optional.of(characters);
    }

    char maxChar() {
        char maxChar = 0;
        for (var dfa : states) {
            for (var transition : dfa.transitions) {
                var charRange = transition.getLeft();
                if (charRange.getStart() > maxChar) {
                    maxChar = charRange.getStart();
                }
                if (charRange.getEnd() > maxChar) {
                    maxChar = charRange.getEnd();
                }
            }
        }
        return maxChar;
    }

    /**
     * Return the largest character that the DFA treats uniquely.
     * <p>
     * Treating a character uniquely means that when we have a regex like "a." the regex can match characters larger
     * than "a", but it doesn't need byteclasses that distinguish those characters from each other.
     * <p>
     * Recognizing that we can handle all characters larger than a certain size with the same byteclass should allow us
     * to use byteclasses on some regexes that couldn't previously use them.
     *
     * @return
     */
    char maxDistinguishedChar() {
        char maxChar = 0;
        for (var dfa : states) {
            for (var transition : dfa.transitions) {
                var charRange = transition.getLeft();
                if (charRange.getStart() > maxChar) {
                    maxChar = charRange.getStart();
                }
                if (charRange.treatsAllNonAsciiIdentically()) {
                    continue;
                }
                if (charRange.getEnd() > maxChar) {
                    maxChar = charRange.getEnd();
                }
            }
        }
        return maxChar;
    }

    /**
     * Calculate a byte[129] of byteClasses that are sufficient to distinguish characters in all transitions of this
     * DFA. Assumes that this DFA consists only of ascii characters.
     * <p>
     * 0 is used to represent that the byte is not in any byteClass.
     *
     * @return byteClasses
     */
    Optional<ByteClasses> byteClasses() {
        List<RangeGroup> rangeGroups = generateRangeGroups();

        int byteClass = 1;
        byte catchAll = ByteClasses.CATCHALL_INVALID;
        var ranges = new byte[65537];
        for (var rangeGroup : rangeGroups) {
            // This only should work because we're only calling this method after checking
            // DFA.maxDistinguishedChar <= 127
            if (rangeGroup.ranges.get(rangeGroup.ranges.size() - 1).getEnd() == '\uFFFF') {
                catchAll = (byte) byteClass;
            }
            for (var range : rangeGroup.ranges) {
                // Fill up to and including range.getEnd(): MAX_CHAR_FOR_BYTECLASSES is
                // itself a valid char (\uFFFF), and leaving it unclassified makes the
                // transition-string encoder emit it as an unclassified (class 0) transition
                Arrays.fill(ranges, range.getStart(), Math.min(range.getEnd() + 1, MAX_CHAR_FOR_BYTECLASSES + 1), (byte) byteClass);
            }
            byteClass++;
            if (byteClass > 255) {
                return Optional.empty();
            }
        }
        if (catchAll == ByteClasses.CATCHALL_INVALID) {
            catchAll = 0;
        }
        return Optional.of(canonicalize(ranges, catchAll));
    }

    /**
     * Renumber the byte classes by order of first appearance in the character table, so that DFAs with the same
     * partition of the alphabet produce equal {@link ByteClasses} (and can share a single BYTE_CLASSES array) even
     * though the order in which their range groups were discovered differs.
     */
    private static ByteClasses canonicalize(byte[] ranges, byte catchAll) {
        int[] remap = new int[256];
        Arrays.fill(remap, -1);
        int next = 0;
        // Index MAX_CHAR_FOR_BYTECLASSES + 1 is a sentinel that the generated BYTE_CLASSES array overwrites with
        // catchAll, so it must not participate in the canonical partition.
        for (int i = 0; i <= MAX_CHAR_FOR_BYTECLASSES; i++) {
            int old = ranges[i] & 0xFF;
            if (remap[old] == -1) {
                remap[old] = next++;
            }
            ranges[i] = (byte) remap[old];
        }
        int canonicalCatchAll = remap[catchAll & 0xFF];
        if (canonicalCatchAll == -1) {
            canonicalCatchAll = next++;
        }
        ranges[MAX_CHAR_FOR_BYTECLASSES + 1] = (byte) canonicalCatchAll;
        return new ByteClasses(ranges, (byte) canonicalCatchAll, next);
    }

    List<RangeGroup> generateRangeGroups() {
        // Sometimes we'll have two disjoint character ranges that can only lead to transitions to the same state, for
        // instance in the regex [A-Za-z]+ing, [A-Z][a-f][h][j-m][o-z] all lead from the state 0-1. By tracking these
        // transitions, we can significantly reduce the number of byteClasses that we produce
        var charRangesToStateTransitions = charRanges();
        var uniqueSets = new HashMap<Set<Pair<Integer, Integer>>, RangeGroup>();
        for (var e : charRangesToStateTransitions.entrySet()) {
            var rangeSet = uniqueSets.computeIfAbsent(e.getValue(), k -> new RangeGroup());
            rangeSet.ranges.add(e.getKey());
        }

        List<RangeGroup> rangeGroups = new ArrayList<>(uniqueSets.values());
        for (var rangeGroup : rangeGroups) {
            Collections.sort(rangeGroup.ranges);
        }
        Collections.sort(rangeGroups);
        return rangeGroups;
    }

    Map<CharRange, Set<Pair<Integer, Integer>>> charRanges() {
        List<CharRange> distinctRanges = getDistinctCharRanges(getSortedTransitions());

        Map<CharRange, Set<Pair<Integer, Integer>>> hashMap = new HashMap<>();
        for (var range : distinctRanges) {
            var set = new HashSet<Pair<Integer, Integer>>();
            hashMap.put(range, set);
            for (var state : states) {
                for (var transition : state.transitions) {
                    if (transition.getLeft().overlaps(range)) {
                        set.add(Pair.of(state.stateNumber, transition.getRight().getStateNumber()));
                    }
                }
            }
        }
        return hashMap;
    }

    /**
     * Create a minimal covering of all character ranges included in DFA with the property that if any two ranges in
     * the DFA disagree on some character, then the covering places those two characters in separate ranges.
     * E.g. [a-z][b-c][g-h] will produce five ranges: [a][b-c][d-f][g-h][i-z]
     *
     * @return a list of non-overlapping character ranges that cover every character the DFA recognizes
     */
    List<CharRange> getDistinctCharRanges(List<CharRange> allTransitions) {

        List<CharRange> derivedRanges = new ArrayList<>();
        char nextStart = '\u0000';
        for (var i = 0; i < allTransitions.size(); i++) {
            var leftRange = allTransitions.get(i);
            nextStart = (char) Math.max(nextStart, leftRange.getStart());
            while (nextStart <= leftRange.getEnd()) {
                var nextEnd = getNextEnd(allTransitions, i, nextStart, leftRange);
                derivedRanges.add(CharRange.of(nextStart, nextEnd));
                if (nextEnd == Character.MAX_VALUE) {
                    return derivedRanges;
                } else {
                    nextStart = (char) (nextEnd + 1);
                }
            }
        }
        return derivedRanges;
    }

    private char getNextEnd(List<CharRange> allTransitions, int i, char nextStart, CharRange leftRange) {
        var nextEnd = leftRange.getEnd();
        for (var j = i + 1; j < allTransitions.size(); j++) {
            var rightRange = allTransitions.get(j);
            if (rightRange.getEnd() < nextStart) {
                continue;
            }
            if (rightRange.getStart() > nextEnd) {
                return nextEnd;
            }
            if (nextStart >= rightRange.getStart()) {
                nextEnd = (char) Math.min(nextEnd, rightRange.getEnd());
            } else {
                nextEnd = (char) (rightRange.getStart() - 1);
            }
        }
        return nextEnd;
    }

    private static char determineEnd(List<CharRange> allTransitions, int i, CharRange startRange) {
        var end = startRange.getEnd();
        for (; i < allTransitions.size(); i++) {
            var otherRange = allTransitions.get(i);
            if (startRange.overlaps(otherRange)) {
                end = (char) Math.min(end, otherRange.getEnd());
            } else {
                return end;
            }
        }
        return end;
    }

    List<CharRange> getSortedTransitions() {
        var uniqueRanges = states.stream().flatMap(s -> s.getTransitions().stream()).map(Pair::getLeft).collect(Collectors.toSet());
        var allTransitions = new ArrayList<>(uniqueRanges);
        Collections.sort(allTransitions);
        return allTransitions;
    }

    private char addRange(List<CharRange> derivedRanges, List<CharRange> allTransitions, char highWaterMark, int i) {
        var range = allTransitions.get(i);
        var start = (char) Math.max(highWaterMark, range.getStart());
        var end = range.getEnd();
        for (var j = i; j < allTransitions.size(); j++) {
            if (end < start) {
                return highWaterMark;
            }
            var secondRange = allTransitions.get(j);
            if (secondRange.getStart() > end) {
                break;
            } else if (secondRange.getStart() == start) {
                end = (char) Math.min(end, secondRange.getEnd());
            }
        }
        derivedRanges.add(CharRange.of(start, end));
        return end;
    }

    protected int charCount() {
        int chars = 0;
        for (Pair<CharRange, DFA> transition : transitions) {
            chars += 1 + (int) transition.getLeft().getEnd() - (int) transition.getLeft().getStart();
        }
        return chars;
    }

    protected int charTotal() {
        int total = 0;
        for (var transition : transitions) {
            total += transition.getLeft().getStart();
        }
        return total;
    }

    public int getStateNumber() {
        return stateNumber;
    }

    @Override
    public String toString() {
        return "DFA{" +
                "accepting=" + accepting +
                ", stateNumber=" + stateNumber +
                (isRoot() ? (", stateCount=" + statesCount()) : "") +
                '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        DFA dfa = (DFA) o;
        return root == dfa.root && stateNumber == dfa.stateNumber;
    }

    @Override
    public int hashCode() {
        return stateNumber;
    }

    /**
     * Check invariants:
     * <ul>
     *     <li>The states reachable from the root should be contained in the states member variable</li>
     *     <li>All states should have distinct stateNumbers</li>
     *     <li>All states should refer to the same root</li>
     * </ul>
     * <p>
     * Only applicable to the root node.
     *
     * @throws IllegalStateException if the invariants are broken
     */
    protected boolean checkRep() {
        assert allStatesReachable() : "Some state was unreachable";
        assert allStates().containsAll(states);
        assert new HashSet<>(states).containsAll(allStates());
        assert states.stream().allMatch(dfa -> dfa.root == this);
        assert states.stream().map(DFA::getStateNumber).count() == states.size();
        assert states.contains(this) : "root not included in states";
        assert states.stream().anyMatch(DFA::isAccepting) : "no accepting state found";
        assert transitions.stream().map(Pair::getRight).allMatch(dfa -> states.contains(dfa));
        assert states.stream().filter(dfa -> dfa.getTransitions().isEmpty()).count() < 2;
        return true;
    }

    private boolean allStatesReachable() {
        for (DFA dfa : states) {
            for (Pair<CharRange, DFA> transition : dfa.transitions) {
                DFA target = transition.getRight();
                if (target.stateNumber > states.size() || states.get(target.stateNumber) != target) {
                    return false;
                }
            }
        }
        return true;
    }

    protected boolean isRoot() {
        return this == root;
    }

    public Optional<DFA> after(String prefix) {
        var dfa = this;
        for (int i = 0; i < prefix.length(); i++) {
            dfa = dfa.transition(prefix.charAt(i));
            if (dfa == null) {
                return Optional.empty();
            }
        }
        return Optional.of(dfa);
    }

    /**
     * Determine if this DFA's forward transitions are of a "well behaved" set, where we can easily check whether the
     * transition's conditions are met. Examples are:
     * - a single contiguous range of characters
     * - a single case insensitive character, e.g. [Ss].
     *
     * @return whether the forward transition can be handled by one of a set of simple predicates.
     */
    public boolean forwardTransitionIsPredicate(CompilationPolicy compilationPolicy) {
        var effectiveTransitions = getTransitionsLeavingZeroState();
        if (effectiveTransitions.size() == 1) {
            var range = effectiveTransitions.get(0).getLeft();
            var count = 1 + (range.getEnd() - range.getStart());
            return count <= CompilationPolicy.PREDICATE_RANGE_SIZE_CUTOFF;
        } else if (effectiveTransitions.size() == 2) {
            var firstRange = effectiveTransitions.get(0).getLeft();
            var secondRange = effectiveTransitions.get(1).getLeft();
            if (firstRange.isSingleCharRange() && secondRange.isSingleCharRange()) {
                return Math.abs(firstRange.getStart() - secondRange.getStart()) == 32;
            }
        }
        return false;
    }

    // TODO: sort of a bad name
    public Optional<boolean[]> initialAsciiBytes() {
        boolean[] initialBytes = new boolean[129];
        for (Pair<CharRange, DFA> transition : transitions) {
            if (transition.getRight().stateNumber == 0) {
                continue;
            }
            CharRange range = transition.getLeft();
            if ((int) range.getEnd() < 128) {
                for (int i = range.getStart(); i <= range.getEnd(); i++) {
                    initialBytes[i] = true;
                }
            } else {
                if ((int) range.getStart() == 128 && range.getEnd() == '\uFFFF') {
                    initialBytes[128] = true;
                } else {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(initialBytes);
    }

    List<Pair<CharRange, DFA>> getTransitionsLeavingZeroState() {
        var effectiveTransitions = new ArrayList<Pair<CharRange, DFA>>();
        for (var transition : transitions) {
            if (transition.getRight().stateNumber != 0) {
                effectiveTransitions.add(transition);
            }
        }
        return effectiveTransitions;
    }

    public DFA forwardFollowingState() {
        if (!allForwardTransitionsLeadToSameState()) {
            throw new IllegalArgumentException("Not allowed to call this method on a dfa that can lead to multiple states");
        }
        return getTransitionsLeavingZeroState().get(0).getRight();
    }

    void pruneDeadStates() {
        var liveStates = findLiveStates();
        for (var state : states) {
            var liveTransitions = new ArrayList<Pair<CharRange, DFA>>();
            for (var transition : state.transitions) {
                if (liveStates.contains(transition.getRight().stateNumber)) {
                    liveTransitions.add(transition);
                }
            }
            state.transitions = liveTransitions;
        }
        var newStates = new ArrayList<DFA>();
        for (var state : states) {
            if (liveStates.contains(state.stateNumber)) {
                newStates.add(state);
            }
        }
        states = newStates;
        for (var i = 0; i < this.states.size(); i++) {
            this.states.get(i).stateNumber = i;
        }
    }

    Set<Integer> findLiveStates() {
        Set<Integer> liveStates = new HashSet<>();
        liveStates.add(root.stateNumber);
        for (var state : states) {
            if (state.isAccepting()) {
                liveStates.add(state.stateNumber);
            }
        }
        boolean changed = true;
        // TODO: O(n^2)
        while (changed) {
            changed = false;
            for (var state : states) {
                if (!liveStates.contains(state.stateNumber)) {
                    for (var transition : state.transitions) {
                        if (liveStates.contains(transition.getRight().stateNumber)) {
                            changed = true;
                            liveStates.add(state.stateNumber);
                        }
                    }
                }
            }
        }
        return liveStates;
    }

    public boolean hasNonSuffix(String infix) {
        for (var state : this.states) {
            var afterInfix = state.after(infix);
            if (afterInfix.map(s -> !s.isAccepting()).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    // Slightly different semantics from canHaveAsProperInfix, may be redundant.
    public boolean hasInfix(String infix) {
        for (var state : this.states) {
            if (state == this) {
                continue;
            }
            var afterInfix = state.after(infix);
            if (afterInfix.map(s -> !s.isAccepting()).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if some match of this DFA contains {@code s} as a proper infix.
     */
    public boolean canHaveAsProperInfix(String s) {
        for (var state : this.states) {
            if (state == this) {
                continue;
            }
            var after = state.after(s);
            if (after.isPresent() && !after.get().isTerminal()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if some match {@code x·m·z} of this DFA has a factor {@code m} that is itself a match, while
     * {@code x·m} is not: {@code x·m·z} and {@code m} match but {@code x·m} does not. Must not be called on a language
     * that matches the empty string.
     */
    public boolean backwardsMatchFromSuffixCanMissEarlierMatches() {
        Set<DFA> live = new HashSet<>();
        for (var state : states) {
            if (state.isAccepting()) {
                live.add(state);
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var state : states) {
                if (!live.contains(state)) {
                    for (var transition : state.getTransitions()) {
                        if (live.contains(transition.getRight())) {
                            live.add(state);
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }

        Set<Long> seen = new HashSet<>();
        Deque<Long> worklist = new ArrayDeque<>();
        long initial = pairEncoding(stateNumber, stateNumber);
        seen.add(initial);
        worklist.add(initial);
        while (!worklist.isEmpty()) {
            long encoded = worklist.pop();
            DFA tail = states.get((int) (encoded >>> 32));
            DFA whole = states.get((int) encoded);
            if (tail.isAccepting() && !whole.isAccepting() && live.contains(whole)) {
                return true;
            }
            // Characters where tail, whole, and the reset target (this, the start state) transition uniformly
            TreeSet<Integer> boundaries = new TreeSet<>();
            for (var edgeList : List.of(tail.getTransitions(), whole.getTransitions(), getTransitions())) {
                for (var edge : edgeList) {
                    boundaries.add((int) edge.getLeft().getStart());
                    boundaries.add(edge.getLeft().getEnd() + 1);
                }
            }
            int start = boundaries.first();
            for (int end : boundaries) {
                if (end > start) {
                    char c = (char) start;
                    var nextWhole = whole.transition(c);
                    if (nextWhole != null) {
                        var nextTail = tail.transition(c);
                        if (nextTail != null) {
                            addPair(nextTail, nextWhole, seen, worklist);
                        }
                        var reset = transition(c);
                        if (reset != null) {
                            addPair(reset, nextWhole, seen, worklist);
                        }
                    }
                }
                start = end;
            }
        }
        return false;
    }

    private void addPair(DFA tail, DFA whole, Set<Long> seen, Deque<Long> worklist) {
        long encoded = pairEncoding(tail.getStateNumber(), whole.getStateNumber());
        if (seen.add(encoded)) {
            worklist.add(encoded);
        }
    }

    private static long pairEncoding(int tailStateNumber, int wholeStateNumber) {
        return ((long) tailStateNumber << 32) | wholeStateNumber;
    }

    public boolean hasNonPrefix(String infix) {
        boolean reEnterable = this.rootIsReenterable();
        for (var state : this.states) {
            if (state == this && !reEnterable) {
                continue;
            }
            var afterInfix = state.after(infix);
            if (afterInfix.isPresent()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if some transition targets the initial state, so the initial state can be re-entered in the
     * middle of a match. Occurrences consumed from the initial state are then not necessarily match starts. Must be
     * called on the root; assumes dead states have been pruned.
     */
    public boolean rootIsReenterable() {
        for (var state : states) {
            for (var transition : state.getTransitions()) {
                if (transition.getRight() == this) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * For each state, the length of every path from that state to an accepting state, or -1 when that length is
     * not uniquely determined (including when no accepting state is reachable).
     */
    int[] distancesToAccepting() {
        if (root.cachedBackwardsDistances != null) {
            return root.cachedBackwardsDistances.clone();
        }
        return computeDistancesToAccepting();
    }

    private int[] computeDistancesToAccepting() {
        List<DFA> states = allStates();
        int[] distances = new int[states.size()];
        Arrays.fill(distances, PATH_UNKNOWN);
        for (int i = 0; i < states.size(); i++) {
            if (states.get(i).isAccepting()) {
                distances[i] = 0;
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < states.size(); i++) {
                for (var transition : states.get(i).getTransitions()) {
                    int targetDistance = distances[transition.getRight().getStateNumber()];
                    if (targetDistance == PATH_UNKNOWN) {
                        continue;
                    }
                    int candidate = targetDistance == PATH_AMBIGUOUS ? PATH_AMBIGUOUS : targetDistance + 1;
                    if (candidate == PATH_AMBIGUOUS) {
                        if (distances[i] != PATH_AMBIGUOUS) {
                            distances[i] = PATH_AMBIGUOUS;
                            changed = true;
                        }
                    } else if (distances[i] == PATH_UNKNOWN) {
                        distances[i] = candidate;
                        changed = true;
                    } else if (distances[i] != PATH_AMBIGUOUS && distances[i] != candidate) {
                        distances[i] = PATH_AMBIGUOUS;
                        changed = true;
                    }
                }
            }
        }
        for (int i = 0; i < distances.length; i++) {
            if (distances[i] == PATH_UNKNOWN) {
                distances[i] = PATH_AMBIGUOUS;
            }
        }
        return distances;
    }

    private static final int PATH_UNKNOWN = -2;
    private static final int PATH_AMBIGUOUS = -1;

    int backwardsIndexOffset() {
        return root.backwardsIndexOffset;
    }

    boolean isBackwardsSuffixRooted() {
        return root.backwardsSuffixRooted;
    }

    DFA copyWithRoot(DFA startState) {
        return copyWithRoot(startState, false);
    }

    DFA copyWithRoot(DFA startState, boolean backwardsSuffixRooted) {
        Set<DFA> reachable = new HashSet<>();
        Deque<DFA> pending = new ArrayDeque<>();
        reachable.add(startState);
        pending.add(startState);
        while (!pending.isEmpty()) {
            DFA state = pending.poll();
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                if (reachable.add(target)) {
                    pending.add(target);
                }
            }
        }
        DFA newRoot = DFA.root(startState.isAccepting());
        Map<DFA, DFA> copies = new HashMap<>();
        copies.put(startState, newRoot);
        int nextStateNumber = 1;
        for (DFA state : states) {
            if (state != startState && reachable.contains(state)) {
                copies.put(state, new DFA(newRoot, state.isAccepting(), nextStateNumber++));
            }
        }
        for (DFA state : states) {
            if (!reachable.contains(state)) {
                continue;
            }
            DFA copy = copies.get(state);
            for (var transition : state.getTransitions()) {
                copy.addTransition(transition.getLeft(), copies.get(transition.getRight()));
            }
        }
        newRoot.backwardsSuffixRooted = backwardsSuffixRooted;
        return newRoot;
    }

    BackwardsSeekPlan backwardsSeekPlan() {
        return root.backwardsSeekPlan;
    }

    void setBackwardsSeekPlan(BackwardsSeekPlan plan) {
        root.backwardsSeekPlan = plan;
    }

    DFA rerootBackwardsTransducer(int newRootStateNumber) {
        int[] oldDistances = distancesToAccepting();
        List<DFA> oldStates = allStates();
        DFA startState = oldStates.get(newRootStateNumber);
        Set<DFA> reachable = new HashSet<>();
        Deque<DFA> pending = new ArrayDeque<>();
        reachable.add(startState);
        pending.add(startState);
        while (!pending.isEmpty()) {
            DFA state = pending.poll();
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                if (reachable.add(target)) {
                    pending.add(target);
                }
            }
        }
        DFA newRoot = DFA.root(startState.isAccepting());
        Map<DFA, DFA> copies = new HashMap<>();
        copies.put(startState, newRoot);
        int nextStateNumber = 1;
        for (DFA state : oldStates) {
            if (state != startState && reachable.contains(state)) {
                copies.put(state, new DFA(newRoot, state.isAccepting(), nextStateNumber++));
            }
        }
        int[] newDistances = new int[nextStateNumber];
        newDistances[0] = oldDistances[startState.stateNumber];
        for (DFA state : oldStates) {
            if (state != startState && reachable.contains(state)) {
                DFA copy = copies.get(state);
                newDistances[copy.stateNumber] = oldDistances[state.stateNumber];
            }
        }
        for (DFA state : oldStates) {
            if (!reachable.contains(state)) {
                continue;
            }
            DFA copy = copies.get(state);
            for (var transition : state.getTransitions()) {
                copy.addTransition(transition.getLeft(), copies.get(transition.getRight()));
            }
        }
        newRoot.cachedBackwardsDistances = newDistances;
        newRoot.backwardsIndexOffset = backwardsIndexOffset;
        newRoot.backwardsSuffixRooted = backwardsSuffixRooted;
        return newRoot;
    }

    DFA copyWithNewRoot(List<Pair<CharRange, DFA>> rootTransitions) {
        Set<DFA> reachable = new HashSet<>();
        Deque<DFA> pending = new ArrayDeque<>();
        for (var transition : rootTransitions) {
            if (reachable.add(transition.getRight())) {
                pending.add(transition.getRight());
            }
        }
        while (!pending.isEmpty()) {
            DFA state = pending.poll();
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                if (reachable.add(target)) {
                    pending.add(target);
                }
            }
        }
        DFA newRoot = DFA.root(false);
        Map<DFA, DFA> copies = new HashMap<>();
        int nextStateNumber = 1;
        for (DFA state : states) {
            if (reachable.contains(state)) {
                copies.put(state, new DFA(newRoot, state.isAccepting(), nextStateNumber++));
            }
        }
        for (DFA state : states) {
            if (!reachable.contains(state)) {
                continue;
            }
            DFA copy = copies.get(state);
            for (var transition : state.getTransitions()) {
                copy.addTransition(transition.getLeft(), copies.get(transition.getRight()));
            }
        }
        for (var transition : rootTransitions) {
            newRoot.addTransition(transition.getLeft(), copies.get(transition.getRight()));
        }
        return newRoot;
    }

    /**
     * Build the backwards transducer rooted at {@code startState}, minimizing it over states with the same output and
     * equivalent transitions, then retaining only states reachable before the scan terminates on a determined output
     * or dead transition.
     */
    DFA buildBackwardsTransducer(DFA startState, int backwardsIndexOffset) {
        int[] coloringBudget = new int[] {MAX_COLORING_SEARCH_NODES};
        DFA result = buildBackwardsTransducerPass(startState, backwardsIndexOffset, coloringBudget);
        // A second pass over the already-pruned transducer can merge partial states that were only separated by
        // states or conflicts that the first pass removed.
        for (int pass = 0; pass < 2 && result.statesCount() > 2; pass++) {
            DFA candidate = result.buildBackwardsTransducerPass(result, backwardsIndexOffset, coloringBudget);
            if (candidate.statesCount() < result.statesCount()) {
                result = candidate;
            } else {
                break;
            }
        }
        return result;
    }

    private DFA buildBackwardsTransducerPass(DFA startState, int backwardsIndexOffset, int[] coloringBudget) {
        int[] distances = distancesToAccepting();
        List<DFA> oldStates = new ArrayList<>(states);
        boolean[] reachableAfterAccepting = new boolean[oldStates.size()];
        boolean canAdvance = canAdvanceFromAcceptingState();
        if (canAdvance) {
            Deque<DFA> queue = new ArrayDeque<>();
            for (DFA state : oldStates) {
                if (state.isAccepting()) {
                    reachableAfterAccepting[state.stateNumber] = true;
                    queue.add(state);
                }
            }
            while (!queue.isEmpty()) {
                DFA state = queue.poll();
                for (var transition : state.getTransitions()) {
                    DFA target = transition.getRight();
                    if (!reachableAfterAccepting[target.stateNumber]) {
                        reachableAfterAccepting[target.stateNumber] = true;
                        queue.add(target);
                    }
                }
            }
        }
        boolean[] ignoredTransitions = new boolean[oldStates.size()];
        boolean[] partialStates = new boolean[oldStates.size()];
        for (int i = 0; i < oldStates.size(); i++) {
            ignoredTransitions[i] = distances[i] >= 0 && !reachableAfterAccepting[i];
            partialStates[i] = !reachableAfterAccepting[i] && distances[i] < 0 && !oldStates.get(i).isAccepting();
        }

        boolean[] reachableMode0 = new boolean[oldStates.size()];
        boolean[] reachableMode1 = new boolean[oldStates.size()];
        Deque<int[]> reachableQueue = new ArrayDeque<>();
        int startMode = startState.isAccepting() ? 1 : 0;
        markState(startState.stateNumber, startMode, reachableMode0, reachableMode1, reachableQueue);
        while (!reachableQueue.isEmpty()) {
            int[] entry = reachableQueue.poll();
            int stateNumber = entry[0];
            int mode = entry[1];
            if (ignoredTransitions[stateNumber]) {
                continue;
            }
            int effectiveMode = mode;
            if (mode == 0) {
                if (distances[stateNumber] >= 0) {
                    continue;
                }
                if (oldStates.get(stateNumber).isAccepting()) {
                    if (!canAdvance) {
                        continue;
                    }
                    effectiveMode = 1;
                }
            } else if (oldStates.get(stateNumber).isAccepting() && !canAdvance) {
                continue;
            }
            for (var transition : oldStates.get(stateNumber).getTransitions()) {
                int targetNumber = transition.getRight().stateNumber;
                int nextMode;
                if (effectiveMode == 1) {
                    nextMode = 1;
                } else if (distances[targetNumber] >= 0) {
                    nextMode = 0;
                } else if (transition.getRight().isAccepting()) {
                    nextMode = canAdvance ? 1 : 0;
                } else {
                    nextMode = 0;
                }
                markState(targetNumber, nextMode, reachableMode0, reachableMode1, reachableQueue);
            }
        }
        List<Integer> activeStates = new ArrayList<>();
        for (int i = 0; i < oldStates.size(); i++) {
            if (reachableMode0[i] || reachableMode1[i]) {
                activeStates.add(i);
            }
        }

        Map<String, Integer> initialClasses = new LinkedHashMap<>();
        int[] classes = new int[oldStates.size()];
        Arrays.fill(classes, -1);
        for (int i : activeStates) {
            String key = distances[i] + "|" + oldStates.get(i).isAccepting() + "|"
                    + ignoredTransitions[i] + "|" + partialStates[i];
            classes[i] = initialClasses.computeIfAbsent(key, k -> initialClasses.size());
        }
        int classCount = initialClasses.size();
        while (true) {
            List<List<Integer>> membersByCurrentClass = new ArrayList<>(classCount);
            for (int c = 0; c < classCount; c++) {
                membersByCurrentClass.add(new ArrayList<>());
            }
            for (int i : activeStates) {
                membersByCurrentClass.get(classes[i]).add(i);
            }
            Map<String, Integer> refinedClasses = new LinkedHashMap<>();
            int[] nextClasses = new int[oldStates.size()];
            for (int c = 0; c < classCount; c++) {
                List<Integer> members = membersByCurrentClass.get(c);
                if (partialStates[members.get(0)]) {
                    // Before the first acceptance, undefined transitions are don't-cares: the input is guaranteed to
                    // continue along an accepting path. Merge states unless they define conflicting transitions on
                    // the same character.
                    int memberCount = members.size();
                    BitSet[] conflicts = new BitSet[memberCount];
                    for (int i = 0; i < memberCount; i++) {
                        conflicts[i] = new BitSet(memberCount);
                    }
                    for (int i = 0; i < memberCount; i++) {
                        for (int j = i + 1; j < memberCount; j++) {
                            if (partialStatesConflict(oldStates.get(members.get(i)), oldStates.get(members.get(j)), classes)) {
                                conflicts[i].set(j);
                                conflicts[j].set(i);
                            }
                        }
                    }
                    int[] memberColors = colorConflictGraph(conflicts, coloringBudget);
                    for (int i = 0; i < memberCount; i++) {
                        int idx = members.get(i);
                        String key = c + ":" + memberColors[i];
                        nextClasses[idx] = refinedClasses.computeIfAbsent(key, k -> refinedClasses.size());
                    }
                } else {
                    for (int idx : members) {
                        StringBuilder key = new StringBuilder();
                        key.append(c);
                        if (!ignoredTransitions[idx]) {
                            key.append('|').append(transducerTransitionSignature(oldStates.get(idx), classes));
                        }
                        nextClasses[idx] = refinedClasses.computeIfAbsent(key.toString(), k -> refinedClasses.size());
                    }
                }
            }
            classes = nextClasses;
            if (refinedClasses.size() == classCount) {
                break;
            }
            classCount = refinedClasses.size();
        }

        List<List<Integer>> membersByClass = new ArrayList<>(classCount);
        for (int c = 0; c < classCount; c++) {
            membersByClass.add(new ArrayList<>());
        }
        for (int i : activeStates) {
            membersByClass.get(classes[i]).add(i);
        }
        int[] representativeByClass = new int[classCount];
        Arrays.fill(representativeByClass, -1);
        for (int i : activeStates) {
            if (representativeByClass[classes[i]] == -1) {
                representativeByClass[classes[i]] = i;
            }
        }
        int[] classDistance = new int[classCount];
        boolean[] classAccepting = new boolean[classCount];
        boolean[] classIgnored = new boolean[classCount];
        List<List<int[]>> classTransitions = new ArrayList<>(classCount);
        for (int c = 0; c < classCount; c++) {
            int stateNumber = representativeByClass[c];
            classDistance[c] = distances[stateNumber];
            classAccepting[c] = oldStates.get(stateNumber).isAccepting();
            classIgnored[c] = ignoredTransitions[stateNumber];
            List<int[]> rawTransitions = new ArrayList<>();
            if (!classIgnored[c]) {
                for (int idx : membersByClass.get(c)) {
                    for (var transition : oldStates.get(idx).getTransitions()) {
                        rawTransitions.add(new int[] {
                                transition.getLeft().getStart(),
                                transition.getLeft().getEnd(),
                                classes[transition.getRight().stateNumber]
                        });
                    }
                }
            }
            classTransitions.add(normalizeTransducerTransitions(rawTransitions));
        }

        int startClass = classes[startState.stateNumber];
        boolean[] classReachableMode0 = new boolean[classCount];
        boolean[] classReachableMode1 = new boolean[classCount];
        boolean[] expanded = new boolean[classCount];
        Deque<int[]> queue = new ArrayDeque<>();
        int classStartMode = oldStates.get(startState.stateNumber).isAccepting() ? 1 : 0;
        markTransducerState(startClass, classStartMode, classReachableMode0, classReachableMode1, queue);
        while (!queue.isEmpty()) {
            int[] entry = queue.poll();
            int stateClass = entry[0];
            int mode = entry[1];
            if (classIgnored[stateClass]) {
                continue;
            }
            int effectiveMode = mode;
            if (mode == 0) {
                if (classDistance[stateClass] >= 0) {
                    continue;
                }
                if (classAccepting[stateClass]) {
                    if (!canAdvance) {
                        continue;
                    }
                    effectiveMode = 1;
                }
            } else if (classAccepting[stateClass] && !canAdvance) {
                continue;
            }
            expanded[stateClass] = true;
            for (int[] transition : classTransitions.get(stateClass)) {
                int targetClass = transition[2];
                int nextMode;
                if (effectiveMode == 1) {
                    nextMode = 1;
                } else if (classDistance[targetClass] >= 0) {
                    nextMode = 0;
                } else if (classAccepting[targetClass]) {
                    nextMode = canAdvance ? 1 : 0;
                } else {
                    nextMode = 0;
                }
                markTransducerState(targetClass, nextMode, classReachableMode0, classReachableMode1, queue);
            }
        }

        List<Integer> otherKeptClasses = new ArrayList<>();
        for (int c = 0; c < classCount; c++) {
            if ((classReachableMode0[c] || classReachableMode1[c]) && c != startClass) {
                otherKeptClasses.add(c);
            }
        }
        otherKeptClasses.sort(Comparator.comparingInt(c -> representativeByClass[c]));

        DFA newRoot = DFA.root(classAccepting[startClass]);
        DFA[] newStatesByClass = new DFA[classCount];
        List<Integer> orderedClasses = new ArrayList<>();
        orderedClasses.add(startClass);
        orderedClasses.addAll(otherKeptClasses);
        int[] newDistances = new int[orderedClasses.size()];
        int nextStateNumber = 1;
        for (int i = 0; i < orderedClasses.size(); i++) {
            int c = orderedClasses.get(i);
            newDistances[i] = classDistance[c];
            if (i == 0) {
                newStatesByClass[c] = newRoot;
            } else {
                newStatesByClass[c] = new DFA(newRoot, classAccepting[c], nextStateNumber++);
            }
        }
        for (int c : orderedClasses) {
            if (!expanded[c]) {
                continue;
            }
            DFA source = newStatesByClass[c];
            for (int[] transition : classTransitions.get(c)) {
                source.addTransition(CharRange.of((char) transition[0], (char) transition[1]),
                        newStatesByClass[transition[2]]);
            }
        }
        newRoot.cachedBackwardsDistances = newDistances;
        newRoot.backwardsIndexOffset = backwardsIndexOffset;
        return newRoot;
    }

    private static final int MAX_EXACT_COLORING_STATES = 16;
    private static final int MAX_COLORING_SEARCH_NODES = 200000;

    private static int[] colorConflictGraph(BitSet[] conflicts, int[] coloringBudget) {
        int[] natural = naturalGreedyColoring(conflicts);
        int[] best = dsaturColoring(conflicts);
        int bestBound = maxColor(best) + 1;
        if (conflicts.length <= MAX_EXACT_COLORING_STATES && bestBound > 2 && coloringBudget[0] > 0) {
            int[] coloring = new int[conflicts.length];
            Arrays.fill(coloring, -1);
            int[] bound = new int[] {bestBound};
            searchColoring(conflicts, coloring, 0, 0, coloringBudget, bound, best);
        }
        if (maxColor(natural) <= maxColor(best)) {
            return natural;
        }
        return best;
    }

    private static int[] naturalGreedyColoring(BitSet[] conflicts) {
        int n = conflicts.length;
        int[] colors = new int[n];
        for (int i = 0; i < n; i++) {
            boolean[] forbidden = new boolean[n];
            for (int j = 0; j < i; j++) {
                if (conflicts[i].get(j)) {
                    forbidden[colors[j]] = true;
                }
            }
            int color = 0;
            while (forbidden[color]) {
                color++;
            }
            colors[i] = color;
        }
        return colors;
    }

    private static int[] dsaturColoring(BitSet[] conflicts) {
        int n = conflicts.length;
        int[] colors = new int[n];
        Arrays.fill(colors, -1);
        int usedColors = 0;
        for (int step = 0; step < n; step++) {
            int chosen = -1;
            int chosenSaturation = -1;
            int chosenDegree = -1;
            for (int v = 0; v < n; v++) {
                if (colors[v] != -1) {
                    continue;
                }
                boolean[] neighborColors = new boolean[n];
                int saturation = 0;
                for (int u = conflicts[v].nextSetBit(0); u >= 0; u = conflicts[v].nextSetBit(u + 1)) {
                    if (colors[u] != -1 && !neighborColors[colors[u]]) {
                        neighborColors[colors[u]] = true;
                        saturation++;
                    }
                }
                int degree = conflicts[v].cardinality();
                if (saturation > chosenSaturation
                        || (saturation == chosenSaturation && degree > chosenDegree)) {
                    chosen = v;
                    chosenSaturation = saturation;
                    chosenDegree = degree;
                }
            }
            boolean[] neighborColors = new boolean[n];
            for (int u = conflicts[chosen].nextSetBit(0); u >= 0; u = conflicts[chosen].nextSetBit(u + 1)) {
                if (colors[u] != -1) {
                    neighborColors[colors[u]] = true;
                }
            }
            int color = 0;
            while (neighborColors[color]) {
                color++;
            }
            colors[chosen] = color;
            usedColors = Math.max(usedColors, color + 1);
        }
        return colors;
    }

    private static void searchColoring(BitSet[] conflicts, int[] colors, int colored, int usedColors,
                                       int[] coloringBudget, int[] bestBound, int[] best) {
        if (coloringBudget[0] <= 0) {
            return;
        }
        coloringBudget[0]--;
        if (usedColors >= bestBound[0]) {
            return;
        }
        if (colored == conflicts.length) {
            if (usedColors < bestBound[0]) {
                bestBound[0] = usedColors;
                System.arraycopy(colors, 0, best, 0, colors.length);
            }
            return;
        }
        int chosen = -1;
        int chosenSaturation = -1;
        int chosenDegree = -1;
        for (int v = 0; v < conflicts.length; v++) {
            if (colors[v] != -1) {
                continue;
            }
            boolean[] neighborColors = new boolean[Math.max(1, usedColors + 1)];
            int saturation = 0;
            for (int u = conflicts[v].nextSetBit(0); u >= 0; u = conflicts[v].nextSetBit(u + 1)) {
                int color = colors[u];
                if (color >= 0) {
                    if (color >= neighborColors.length) {
                        neighborColors = Arrays.copyOf(neighborColors, color + 1);
                    }
                    if (!neighborColors[color]) {
                        neighborColors[color] = true;
                        saturation++;
                    }
                }
            }
            int degree = conflicts[v].cardinality();
            if (saturation > chosenSaturation
                    || (saturation == chosenSaturation && degree > chosenDegree)) {
                chosen = v;
                chosenSaturation = saturation;
                chosenDegree = degree;
            }
        }
        boolean[] forbidden = new boolean[usedColors + 1];
        for (int u = conflicts[chosen].nextSetBit(0); u >= 0; u = conflicts[chosen].nextSetBit(u + 1)) {
            if (colors[u] >= 0) {
                forbidden[colors[u]] = true;
            }
        }
        int maxTrial = Math.min(usedColors, bestBound[0] - 1);
        for (int color = 0; color <= maxTrial; color++) {
            if (color < forbidden.length && forbidden[color]) {
                continue;
            }
            colors[chosen] = color;
            searchColoring(conflicts, colors, colored + 1, Math.max(usedColors, color + 1),
                    coloringBudget, bestBound, best);
            colors[chosen] = -1;
            if (coloringBudget[0] <= 0) {
                return;
            }
        }
    }

    private static int maxColor(int[] colors) {
        int max = -1;
        for (int color : colors) {
            max = Math.max(max, color);
        }
        return max;
    }

    private static boolean partialStatesConflict(DFA left, DFA right, int[] classes) {
        var leftTransitions = left.getTransitions();
        var rightTransitions = right.getTransitions();
        int i = 0;
        int j = 0;
        while (i < leftTransitions.size() && j < rightTransitions.size()) {
            CharRange leftRange = leftTransitions.get(i).getLeft();
            CharRange rightRange = rightTransitions.get(j).getLeft();
            if (leftRange.getEnd() < rightRange.getStart()) {
                i++;
                continue;
            }
            if (rightRange.getEnd() < leftRange.getStart()) {
                j++;
                continue;
            }
            int leftClass = classes[leftTransitions.get(i).getRight().stateNumber];
            int rightClass = classes[rightTransitions.get(j).getRight().stateNumber];
            if (leftClass != rightClass) {
                return true;
            }
            if (leftRange.getEnd() < rightRange.getEnd()) {
                i++;
            } else if (rightRange.getEnd() < leftRange.getEnd()) {
                j++;
            } else {
                i++;
                j++;
            }
        }
        return false;
    }

    private static List<int[]> normalizeTransducerTransitions(List<int[]> transitions) {
        transitions.sort((left, right) -> {
            if (left[0] != right[0]) {
                return Integer.compare(left[0], right[0]);
            }
            if (left[1] != right[1]) {
                return Integer.compare(left[1], right[1]);
            }
            return Integer.compare(left[2], right[2]);
        });
        List<int[]> normalized = new ArrayList<>();
        for (int[] transition : transitions) {
            if (normalized.isEmpty()) {
                normalized.add(new int[] {transition[0], transition[1], transition[2]});
                continue;
            }
            int[] previous = normalized.get(normalized.size() - 1);
            if (transition[0] <= previous[1]) {
                if (transition[2] != previous[2]) {
                    throw new IllegalStateException("Conflicting transducer transitions for the same character");
                }
                previous[1] = Math.max(previous[1], transition[1]);
            } else if (transition[0] == previous[1] + 1 && transition[2] == previous[2]) {
                previous[1] = transition[1];
            } else {
                normalized.add(new int[] {transition[0], transition[1], transition[2]});
            }
        }
        return normalized;
    }

    private static void markState(int stateNumber, int mode, boolean[] reachableMode0, boolean[] reachableMode1,
                                  Deque<int[]> queue) {
        boolean[] visited = mode == 0 ? reachableMode0 : reachableMode1;
        if (!visited[stateNumber]) {
            visited[stateNumber] = true;
            queue.add(new int[] {stateNumber, mode});
        }
    }

    private static void markTransducerState(int stateClass, int mode, boolean[] reachableMode0,
                                            boolean[] reachableMode1, Deque<int[]> queue) {
        boolean[] visited = mode == 0 ? reachableMode0 : reachableMode1;
        if (!visited[stateClass]) {
            visited[stateClass] = true;
            queue.add(new int[] {stateClass, mode});
        }
    }

    private static String transducerTransitionSignature(DFA state, int[] classes) {
        List<int[]> intervals = new ArrayList<>();
        int next = 0;
        for (var transition : state.getTransitions()) {
            int start = transition.getLeft().getStart();
            int end = transition.getLeft().getEnd();
            if (start > next) {
                addSignatureInterval(intervals, next, start - 1, -1);
            }
            addSignatureInterval(intervals, start, end, classes[transition.getRight().stateNumber]);
            next = end + 1;
        }
        if (next <= Character.MAX_VALUE) {
            addSignatureInterval(intervals, next, Character.MAX_VALUE, -1);
        }
        StringBuilder signature = new StringBuilder();
        for (int[] interval : intervals) {
            signature.append(interval[0]).append('-').append(interval[1]).append(':').append(interval[2]).append(';');
        }
        return signature.toString();
    }

    private static void addSignatureInterval(List<int[]> intervals, int start, int end, int targetClass) {
        if (!intervals.isEmpty()) {
            int[] previous = intervals.get(intervals.size() - 1);
            if (previous[1] + 1 == start && previous[2] == targetClass) {
                previous[1] = end;
                return;
            }
        }
        intervals.add(new int[] {start, end, targetClass});
    }

    public boolean canAdvanceFromAcceptingState() {
        for (var state : states) {
            if (state.isAccepting() && !state.transitions.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public Optional<Integer> tailLoop() {
        var acceptingStates = acceptingStates();
        if (acceptingStates.size() == 1) {
            var acceptingState = acceptingStates.iterator().next();
            if (acceptingState.isSelfLoopOnly() && acceptingState.getStateNumber() + 1 == statesCount()) {
                return Optional.of(acceptingState.getStateNumber());
            }
        }
        return Optional.empty();
    }

    private boolean isSelfLoopOnly() {
        if (transitions.isEmpty()) {
            return false;
        }
        for (var transition : transitions) {
            if (transition.getRight() != this) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns a boolean[129] mask indicating which characters this self-loop-only state accepts.
     * mask[0..127] indicates acceptance for each ASCII character; mask[128] indicates whether
     * all non-ASCII characters (128-65535) are accepted. Returns empty if the acceptance pattern
     * for non-ASCII is too complex for this representation.
     */
    public Optional<boolean[]> tailLoopCharMask() {
        if (!isSelfLoopOnly()) {
            return Optional.empty();
        }
        boolean[] mask = new boolean[129];
        boolean nonAsciiCovered = false;

        for (var transition : transitions) {
            CharRange range = transition.getLeft();
            int start = range.getStart();
            int end = range.getEnd();

            // Mark ASCII characters (0-127)
            int asciiEnd = Math.min(end, 127);
            for (int i = start; i <= asciiEnd; i++) {
                mask[i] = true;
            }

            // Handle non-ASCII (128-65535)
            if (end >= 128) {
                if (start <= 128 && end == '\uFFFF') {
                    // Covers all non-ASCII
                    mask[128] = true;
                    nonAsciiCovered = true;
                } else {
                    // Partial non-ASCII coverage: can't represent efficiently
                    return Optional.empty();
                }
            }
        }

        if (!nonAsciiCovered) {
            mask[128] = false;
        }

        return Optional.of(mask);
    }
}

