# Reverse-search analysis gaps

Derived from the backwards corpus in `needle-compiler/src/test/resources/backwards.txt` (84 rows):
22 output-side cuts, 23 start-state seeks, 27 normal backwards transducers with no seek, and 12
suffix-search/relaxed-suffix patterns that bypass the normal backwards method.

## Identified gaps

1. **Output-cut plans still emit unused backwards transducers**
   - An output-cut plan returns directly from the seek loop without using the minimized reversed
     state table, `BACKWARDS_DISTANCE`, or `wasAcceptedBackwards`.
   - Examples with substantial state tables still emitted:
     - `\x2fpser\x3f[A-F0-9]{3,84}(BBZ|BBY)` (88 reversed states)
     - `/board\.php\?(m=[0-9A-F]{0,12}&)?(v=([abcef]|\d+\.\d+))` (16 states)
     - `\s[a-zA-Z]{0,12}ing\s` (15 states)
   - Suppressing the reversed transducer artifacts when an output plan covers the search could reduce
     class size and compile time.

2. **Case-insensitive leading anchor collides with an interior character**
   - `([Ss]herlock)|([Hh]olmes)` gets no seek plan.
   - The leading anchor set includes lowercase `h` from `[Hh]olmes`, but `h` also appears internally
     before the start in `Sherlock` reversed (`k c o l r e h S`).
   - Branch-sensitive cuts or multi-character verification could avoid the collision.

3. **Fixed literal prefix blocked by a variable word segment**
   - `Sherlock\s\w{1,20}ed` has 22 reversed states and no seek plan.
   - A single-character leading seek on `S` collides with `\w` containing `S`.
   - The `\s` separator is unique inside the match. Seeking backwards for `\s` finds the boundary
     after the word segment, and the remaining fixed literal `Sherlock` has known length 8.
   - Generalizing output cuts to transitions entering states with a uniform determined remaining
     distance (not only accepting sinks at distance 0) would discover this plan: return
     `separatorIndex - 8`.

4. **Bounded-gap patterns remain large with no seek**
   - `Holmes.{0,25}Watson|Watson.{0,25}Holmes` has 334 reversed states.
   - `Holmes.{1,10}Watson|Watson.{1,10}Holmes` has 109 reversed states.
   - Leading `H`/`W` cuts collide with the arbitrary gap `.`, so output cuts are rejected.
   - Candidates for bounded-gap structural analysis or reusing required-infix positions from the
     forward search.

5. **Accepting loops block direct output cuts**
   - `[0-9]+`, `((a)|(b))+`, and similar patterns have accepting states with self-loops, so they are
     not terminal sinks.
   - Extending output cuts to handle a final accepting loop (for example, scanning backward over a
     class run and returning its earliest start) could eliminate state-table work for these common
     patterns.

6. **Backtracking repetition family leaves no seek plan**
   - `a?a?aa`, `a?a?a?a?aaaa`, and longer variants skip the shared `a+a...` suffix, but the remaining
     bounded optional `a?` prefix still grows a transducer with no seek plan.
   - This is a candidate for a bounded optional-prefix/run analysis.

## Corpus note

The 12 suffix-search/relaxed-suffix patterns do not use the normal backwards DFA method and should be
categorized separately when tracking backwards-analysis progress.
