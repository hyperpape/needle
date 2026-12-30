# Backwards transducer analysis plan

## Options considered

1. **Runtime-mode pruning before minimization**
   - Remove states that cannot be visited by the actual backward scan before building partial-state conflict graphs.
   - Gain: avoids artificial conflicts from unreachable states, reducing state count and coloring work.
   - Tradeoff: one additional reachability traversal.

2. **Post-minimization coarsening**
   - Re-run minimization over the already-pruned transducer to merge partial states that were split before
     unreachable/irrelevant states were removed.
   - Gain: recovers from local coloring decisions that over-split a later-reducible state set.
   - Tradeoff: additional minimization passes during compilation.

3. **Better partial-state minimization**
   - Use conflict-graph coloring with DSATUR and exact branch-and-bound for small groups.
   - Use an anytime search with a shared node budget, skipping exact search when a 2-coloring already proves
     optimality.
   - Gain: smaller transducers on adversarial conflict graphs without unbounded compile time.
   - Tradeoff: graph coloring is NP-hard; hard large groups still fall back to heuristic coloring.

4. **Phase-split transducer (deferred)**
   - Separate pre- and post-acceptance state layers so each phase can minimize independently.
   - Tradeoff: possible state duplication and runtime phase/mode handling; uncertain net win.

5. **Re-root and prune after seek selection (implemented)**
   - Re-root the backwards transducer at the chosen seek source state, drop unreachable states, and re-minimize.
   - Gain: removes states before the seek source from the emitted transducer.
   - Example: `b.*\da*` has a single dominating `b` edge from state 1; re-rooting drops state 0 and reduces the
     transducer from 3 states to 2.
   - Tradeoff: state remapping preserves cached distances and re-runs minimization once.

6. **Generalized seek/dominator analysis (implemented for single-state cuts)**
   - Analyze dominating states along an accepting path, with a cut consisting of all non-self-loop transitions
     leaving a state, merged into normalized character ranges.
   - Gain: finds deeper seek sources when a state has several exit ranges, enabling option 5 to prune more states.
   - Example: `[abc][ce]*ed{1,3}` cannot use a single dominating edge; its dominating state 1 has exit union
     `[a-c]`, and re-rooting there reduces 4 states to 3. `[cd][acd]\w*\d` similarly drops from 4 to 3 using
     exit ranges `[a]` and `[c-d]`.
   - Tradeoff: dominance checks run per state on the accepting path, and generated seek conditions may test a small
     union of ranges.

7. **Apply reduction to suffix-driven search DFAs (implemented)**
   - Re-root `dfaReversedSearch` at the post-suffix state and prune states unreachable from it for suffix and
     relaxed-suffix searches.
   - Gain: smaller emitted state tables and classfiles; no change to the number of scanned characters.
   - Example: `\s+[Ss]herlock` suffix search DFA drops from 10 states to 3; its snapshot class shrinks from
     4124 to 4079 bytes. Specs can also reuse a finer byte-class partition from another DFA to avoid emitting an
     extra 64KB `BYTE_CLASSES` array and initializer.
   - Tradeoff: those methods retain language-preserving behavior only; pre-acceptance don't-care merging is not
     applied because arbitrary suffix occurrences may not be matches.

8. **Structural regex hints (future)**
   - Use AST information such as trailing literals and required factors when factorization is incomplete.
   - Tradeoff: coupling analysis to AST structure and flags.


9. **Terminal-output cut seeks (implemented)**
   - Analyze the exact reversed DFA before partial minimization and determined-transition pruning.
   - Find transitions entering states with a uniform determined distance to acceptance, use their labels as the seek
     set, and compute the minimum depth to a cut source. Starting the scan at that offset skips bounded suffix
     occurrences of the seek labels; then no reachable non-cut edge may use a seek label before the cut.
   - Gain: the scan returns the start directly (adjusted by the target remaining distance) without running the
     backwards transducer.
   - Example: `\s[a-zA-Z]{0,12}ing\s?` finds the leading `\s` cut; `minOffset = 3`, so it skips the optional
     trailing whitespace and scans backward for the leading whitespace. `Sherlock|Holmes|Watson|Irene|Adler|John|Baker`
     discovers the cut on uppercase name initials. `Sherlock\s\w{1,20}ed` seeks for `\s` and returns
     `separator - 8` using the determined distance of the fixed `Sherlock` prefix.
   - Tradeoff: targets in a cut must share a determined distance and seek labels cannot reappear before the cut;
     bounded prefix phases or arbitrary non-sink cuts are still unsupported.

## Implemented plan (options 1-3)

Options 1-3 are implemented in `DFA.buildBackwardsTransducer`:

- Pre-acceptance partial states are minimized with partial-transition compatibility, retaining exact behavior for
  post-acceptance states and grouping terminal outputs by distance.
- Runtime-reachable states are identified before partition refinement so unreachable states do not affect conflict
  graphs.
- Conflict graphs are colored with natural greedy, DSATUR, and bounded exact branch-and-bound. Negative/simple cases
  skip exact search, and the node budget is shared across calls and coarsening passes.
- A bounded post-pass reruns minimization on the reduced transducer when it can reduce the state count.

## Examples from earlier commits

- `[Ss]herlock`: fixed-length suffix handling reduces the reversed transducer from 8 states to 1 (fixed-length
  simplification).
- `anywhere|somewhere`: shared suffix `where` is skipped; the transducer has 3 states and starts 5 characters back.
- `Holmes.{1,10}Watson|Watson.{1,10}Holmes`: same-length suffix alternatives let the scan start 5 characters back and
  branch on `H`/`W`; the reversed DFA is reduced from 122 states to 109.
- `[a-z]*bear((ac)+|(ab)+)`: conflict between variable suffix characters and the trailing bear literal is handled by
  a backward scan for the mandatory `e` edge; the minimized transducer has 3 states.
- `[a-z]*bear(a+|(ab)+)`: partial pre-acceptance merging and dominating-edge seek give a 3-state transducer.
- `Sherlock|Holmes|Watson|Irene|Adler|John|Baker`: reversed DFA 31 states to 5-state transducer; the unresolved
  state after `n` merges with the root under don't-care semantics.
- `qar|qqxr|qqas|qbs|qqct|qyt|qqbu|qcu`: adversarial P4 conflict graph; old greedy coloring gave 5 states, exact
  coloring gives 4. This came from the conflict-graph coloring work (`cffef403`), not `1d09a93f`.
- `anywhere|somewhere` before start-state pre-pruning produced 4 states; pre-pruning removes unreachable suffix-chain
  states and gives 3. This came from `cffef403`, not `1d09a93f`.
- `[a-z]*bear((ac)+|(ab)+)` is a regression guard for over-splitting: natural-greedy tie-breaking (`245a95a7`)
  keeps it at 3 states instead of 4.
- `\s+[Ss]herlock`: currently uses the suffix-driven search path with a 10-state reversed search DFA although only 3
  states are reachable from the suffix entry; this motivates option 7.
- Generalized seek plus re-root examples: `b.*\da*` reduces 3 -> 2 states; `[abc][ce]*ed{1,3}` reduces 4 -> 3
  states (old single-edge seek chose the root, while the multi-exit cut finds state 1); `[cd][acd]\w*\d` reduces
  4 -> 3 states.
- Stress benchmarks live in `benchmarks/src/main/java/com/justinblank/strings/BackwardsTransducerBenchmark.java`:
  `adversarialColoring`, `overlappingSuffix`, `longMandatoryLiteral`, `longSuffixBranches`, `literalUnion`,
  `denseVariableLength`, and `suffixSearch`.

## Status of `1d09a93f` (options 1-3)

No state-count improvement from `1d09a93f` has been demonstrated yet:

- all existing snapshot transducers and all seven benchmark cases have identical state counts before and after it;
- 3000 randomly generated regexes produced identical transducers in both versions;
- benchmark timings are within noise of the previous version, with the extra coarsening pass offset by skipping exact
  search when two colors already prove optimality.

`1d09a93f` currently provides structural safeguards: it avoids putting runtime-unreachable states into conflict
graphs, bounds exact-search work with a shared budget, and allows a bounded second pass to recover from over-splitting.
A concrete pattern where the post-coarsening pass reduces the final state count still needs to be constructed.
