package com.justinblank.strings;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.TreeSet;

/**
 * A seek plan for the backwards scan. A plan either seeks to a dominating state in the backwards transducer and
 * resumes the state machine there, or seeks to a cut of transitions entering terminal output states and returns the
 * match start directly.
 */
final class BackwardsSeekPlan {

    enum Kind {
        START_STATE,
        OUTPUT
    }

    final Kind kind;
    final int sourceState;
    final List<CharRange> seekRanges;
    final boolean escapeWhenInRanges;
    final int minimumOffset;
    final int outputDistance;
    boolean rerooted;

    private BackwardsSeekPlan(Kind kind, int sourceState, List<CharRange> seekRanges, boolean escapeWhenInRanges,
                              int minimumOffset, int outputDistance) {
        this.kind = kind;
        this.sourceState = sourceState;
        this.seekRanges = seekRanges;
        this.escapeWhenInRanges = escapeWhenInRanges;
        this.minimumOffset = minimumOffset;
        this.outputDistance = outputDistance;
    }

    static BackwardsSeekPlan startState(int sourceState, List<CharRange> seekRanges, boolean escapeWhenInRanges) {
        return new BackwardsSeekPlan(Kind.START_STATE, sourceState, seekRanges, escapeWhenInRanges, 0, -1);
    }

    static BackwardsSeekPlan output(List<CharRange> seekRanges, int minimumOffset, int outputDistance) {
        return new BackwardsSeekPlan(Kind.OUTPUT, 0, seekRanges, true, minimumOffset, outputDistance);
    }

    boolean isOutputSeek() {
        return kind == Kind.OUTPUT;
    }

    static BackwardsSeekPlan analyze(DFA dfa) {
        int[] distances = dfa.distancesToAccepting();
        if (dfa.isAccepting() || distances[0] >= 0) {
            return null;
        }
        List<DFA> states = dfa.allStates();
        int n = states.size();
        boolean[] terminal = new boolean[n];
        for (int i = 0; i < n; i++) {
            terminal[i] = states.get(i).isAccepting() || distances[i] >= 0;
        }

        int[] parent = new int[n];
        Arrays.fill(parent, -2);
        Deque<DFA> queue = new ArrayDeque<>();
        parent[0] = -1;
        queue.add(states.get(0));
        int target = -1;
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            if (terminal[state.getStateNumber()]) {
                target = state.getStateNumber();
                break;
            }
            for (var transition : state.getTransitions()) {
                DFA next = transition.getRight();
                int nextNumber = next.getStateNumber();
                if (parent[nextNumber] == -2) {
                    parent[nextNumber] = state.getStateNumber();
                    queue.add(next);
                }
            }
        }
        if (target == -1) {
            return null;
        }

        List<Integer> path = new ArrayList<>();
        for (int state = target; state != -1; state = parent[state]) {
            path.add(state);
        }
        java.util.Collections.reverse(path);

        for (int pathIndex = path.size() - 2; pathIndex >= 0; pathIndex--) {
            int source = path.get(pathIndex);
            if (!dominatesTerminals(states, terminal, source)) {
                continue;
            }
            DFA sourceState = states.get(source);
            List<CharRange> exitRanges = new ArrayList<>();
            List<CharRange> selfLoopRanges = new ArrayList<>();
            for (var transition : sourceState.getTransitions()) {
                if (transition.getRight().getStateNumber() == source) {
                    selfLoopRanges.add(transition.getLeft());
                } else {
                    exitRanges.add(transition.getLeft());
                }
            }
            if (exitRanges.isEmpty() || (source == 0 && selfLoopRanges.isEmpty())) {
                continue;
            }
            if (source == 0) {
                List<CharRange> normalizedExits = normalizeRanges(exitRanges);
                List<CharRange> normalizedSelfLoops = normalizeRanges(selfLoopRanges);
                if (normalizedExits.size() <= normalizedSelfLoops.size()) {
                    return BackwardsSeekPlan.startState(0, normalizedExits, true);
                }
                return BackwardsSeekPlan.startState(0, normalizedSelfLoops, false);
            }
            if (hasRangesBeforeState(states, source, exitRanges)) {
                continue;
            }
            return BackwardsSeekPlan.startState(source, normalizeRanges(exitRanges), true);
        }
        return null;
    }

    /**
     * Analyzes an exact reversed DFA for a cut of edges entering states with a uniform determined distance to
     * acceptance. Every accepting path must cross the cut, and the cut labels must not occur on paths after skipping
     * the minimum number of characters before the cut.
     */
    static BackwardsSeekPlan analyzeOutputCut(DFA dfa) {
        if (dfa.isAccepting()) {
            return null;
        }
        List<DFA> states = dfa.allStates();
        int n = states.size();
        int[] distances = dfa.distancesToAccepting();

        int[] depth = new int[n];
        Arrays.fill(depth, -1);
        Deque<DFA> queue = new ArrayDeque<>();
        depth[0] = 0;
        queue.add(states.get(0));
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            int sourceNumber = state.getStateNumber();
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                int targetNumber = target.getStateNumber();
                if (depth[targetNumber] == -1) {
                    depth[targetNumber] = depth[sourceNumber] + 1;
                    queue.add(target);
                }
            }
        }

        TreeSet<Integer> candidateDistances = new TreeSet<>();
        for (int distance : distances) {
            if (distance >= 0) {
                candidateDistances.add(distance);
            }
        }

        BackwardsSeekPlan best = null;
        for (int outputDistance : candidateDistances) {
            boolean[] targetState = new boolean[n];
            for (int i = 0; i < n; i++) {
                targetState[i] = distances[i] == outputDistance;
            }

            List<CharRange> cutRanges = new ArrayList<>();
            int minimumSourceDepth = Integer.MAX_VALUE;
            for (DFA state : states) {
                int sourceNumber = state.getStateNumber();
                if (depth[sourceNumber] < 0) {
                    continue;
                }
                for (var transition : state.getTransitions()) {
                    if (targetState[transition.getRight().getStateNumber()]) {
                        cutRanges.add(transition.getLeft());
                        minimumSourceDepth = Math.min(minimumSourceDepth, depth[sourceNumber]);
                    }
                }
            }
            if (cutRanges.isEmpty() || minimumSourceDepth == Integer.MAX_VALUE) {
                continue;
            }
            if (!cutSeparatesAccepting(states, targetState)) {
                continue;
            }
            List<CharRange> normalizedCutRanges = normalizeRanges(cutRanges);

            boolean[] atDepth = new boolean[n];
            atDepth[0] = true;
            for (int step = 0; step < minimumSourceDepth; step++) {
                boolean[] next = new boolean[n];
                for (int i = 0; i < n; i++) {
                    if (!atDepth[i]) {
                        continue;
                    }
                    for (var transition : states.get(i).getTransitions()) {
                        next[transition.getRight().getStateNumber()] = true;
                    }
                }
                atDepth = next;
            }

            boolean[] reachable = new boolean[n];
            Deque<DFA> remaining = new ArrayDeque<>();
            for (int i = 0; i < n; i++) {
                if (atDepth[i]) {
                    reachable[i] = true;
                    remaining.add(states.get(i));
                }
            }
            boolean clean = true;
            while (!remaining.isEmpty() && clean) {
                DFA state = remaining.poll();
                for (var transition : state.getTransitions()) {
                    if (targetState[transition.getRight().getStateNumber()]) {
                        continue;
                    }
                    if (overlapsAny(transition.getLeft(), normalizedCutRanges)) {
                        clean = false;
                        break;
                    }
                    DFA target = transition.getRight();
                    int targetNumber = target.getStateNumber();
                    if (!reachable[targetNumber]) {
                        reachable[targetNumber] = true;
                        remaining.add(target);
                    }
                }
            }
            if (!clean) {
                continue;
            }

            BackwardsSeekPlan candidate = BackwardsSeekPlan.output(
                    normalizedCutRanges, minimumSourceDepth, outputDistance);
            if (best == null || betterOutputPlan(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    private static boolean cutSeparatesAccepting(List<DFA> states, boolean[] targetState) {
        boolean[] reachable = new boolean[states.size()];
        Deque<DFA> queue = new ArrayDeque<>();
        reachable[0] = true;
        queue.add(states.get(0));
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            if (state.isAccepting()) {
                return false;
            }
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                int targetNumber = target.getStateNumber();
                if (targetState[targetNumber] || reachable[targetNumber]) {
                    continue;
                }
                reachable[targetNumber] = true;
                queue.add(target);
            }
        }
        return true;
    }

    private static boolean betterOutputPlan(BackwardsSeekPlan candidate, BackwardsSeekPlan current) {
        int candidateComplexity = rangeComplexity(candidate.seekRanges);
        int currentComplexity = rangeComplexity(current.seekRanges);
        if (candidateComplexity != currentComplexity) {
            return candidateComplexity < currentComplexity;
        }
        if (candidate.minimumOffset != current.minimumOffset) {
            return candidate.minimumOffset > current.minimumOffset;
        }
        return candidate.outputDistance < current.outputDistance;
    }

    private static int rangeComplexity(List<CharRange> ranges) {
        int complexity = 0;
        for (CharRange range : ranges) {
            complexity += range.isSingleCharRange() ? 1 : 2;
        }
        return complexity;
    }

    private static boolean dominatesTerminals(List<DFA> states, boolean[] terminal, int source) {
        if (source == 0) {
            return true;
        }
        boolean[] reachable = new boolean[states.size()];
        Deque<DFA> queue = new ArrayDeque<>();
        reachable[0] = true;
        queue.add(states.get(0));
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                int targetNumber = target.getStateNumber();
                if (targetNumber == source || reachable[targetNumber]) {
                    continue;
                }
                if (terminal[targetNumber]) {
                    return false;
                }
                reachable[targetNumber] = true;
                queue.add(target);
            }
        }
        return true;
    }

    private static boolean hasRangesBeforeState(List<DFA> states, int source, List<CharRange> exitRanges) {
        boolean[] before = new boolean[states.size()];
        Deque<DFA> queue = new ArrayDeque<>();
        before[0] = true;
        queue.add(states.get(0));
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            for (var transition : state.getTransitions()) {
                DFA target = transition.getRight();
                if (target.getStateNumber() == source) {
                    if (overlapsAny(transition.getLeft(), exitRanges)) {
                        return true;
                    }
                    continue;
                }
                if (overlapsAny(transition.getLeft(), exitRanges)) {
                    return true;
                }
                if (!before[target.getStateNumber()]) {
                    before[target.getStateNumber()] = true;
                    queue.add(target);
                }
            }
        }
        return false;
    }

    private static boolean overlapsAny(CharRange range, List<CharRange> ranges) {
        for (CharRange other : ranges) {
            if (range.getStart() <= other.getEnd() && other.getStart() <= range.getEnd()) {
                return true;
            }
        }
        return false;
    }

    private static List<CharRange> normalizeRanges(List<CharRange> ranges) {
        List<CharRange> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(r -> r.getStart()));
        List<CharRange> result = new ArrayList<>();
        for (CharRange range : sorted) {
            if (result.isEmpty()) {
                result.add(range);
                continue;
            }
            CharRange previous = result.get(result.size() - 1);
            if ((int) range.getStart() <= (int) previous.getEnd() + 1) {
                result.set(result.size() - 1,
                        CharRange.of(previous.getStart(), (char) Math.max(previous.getEnd(), range.getEnd())));
            } else {
                result.add(range);
            }
        }
        return result;
    }
}
