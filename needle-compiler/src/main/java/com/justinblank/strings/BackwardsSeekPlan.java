package com.justinblank.strings;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * A dominating state in the backwards transducer whose outgoing non-self-loop transitions have labels that do not
 * occur on any path before that state. Scanning backwards for any of those labels and then resuming from the state
 * skips the preceding portion of the transducer.
 */
final class BackwardsSeekPlan {

    final int sourceState;
    final List<CharRange> seekRanges;
    final boolean escapeWhenInRanges;
    boolean rerooted;

    BackwardsSeekPlan(int sourceState, List<CharRange> seekRanges, boolean escapeWhenInRanges) {
        this.sourceState = sourceState;
        this.seekRanges = seekRanges;
        this.escapeWhenInRanges = escapeWhenInRanges;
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
                    return new BackwardsSeekPlan(0, normalizedExits, true);
                }
                return new BackwardsSeekPlan(0, normalizedSelfLoops, false);
            }
            if (hasRangesBeforeState(states, source, exitRanges)) {
                continue;
            }
            return new BackwardsSeekPlan(source, normalizeRanges(exitRanges), true);
        }
        return null;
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
