package com.justinblank.strings;

/**
 * Runtime capture data embedded in a generated matcher class. The tagged
 * instruction program is decoded lazily, so a matcher that never exposes groups
 * does not pay to build the capture machine.
 *
 * <p>Groups are resolved without a machine whenever a compiler-proven plan
 * exists: a {@link DirectCapturePlan} for boundaries proven from the match span,
 * or a {@link SuffixCapturePlan} for ambiguous-delimiter fields. Otherwise a
 * capture machine runs.</p>
 *
 * <p>The plans and machines are immutable and built at most once per generated
 * class, then shared by every matcher.</p>
 */
public final class CaptureSupport {

    private static final CaptureSupport EMPTY = new CaptureSupport(0, null, null, null, false);

    /**
     * The shared support for a pattern with no capturing groups. It holds zero
     * groups and no program, so a group-less matcher allocates no support of its
     * own and every accessor is either the whole-match fast path or an
     * out-of-range error. Its {@code captures} is unreachable.
     */
    public static CaptureSupport empty() {
        return EMPTY;
    }

    private final int groupCount;
    private final int[] program;
    private final DirectCapturePlan directPlan;
    private final SuffixCapturePlan suffixPlan;
    private final boolean leftmostLongest;
    private volatile RegexInstr[] decoded;
    private volatile CaptureMachine machine;
    private volatile BoundedBacktracker backtracker;
    private volatile boolean enginesInitialized;

    private CaptureSupport(int groupCount, int[] program, DirectCapturePlan directPlan, SuffixCapturePlan suffixPlan, boolean leftmostLongest) {
        if (groupCount < 0) {
            throw new IllegalArgumentException("groupCount cannot be negative");
        }
        if (directPlan == null && suffixPlan == null && program == null && groupCount > 0) {
            throw new IllegalArgumentException("dynamic captures require a capture program");
        }
        this.groupCount = groupCount;
        this.program = program;
        this.directPlan = directPlan;
        this.suffixPlan = suffixPlan;
        this.leftmostLongest = leftmostLongest;
    }

    public static CaptureSupport create(int groupCount, int[] program, int[] directPlan, String directPlanLiterals, int[] suffixPlan, boolean leftmostLongest) {
        if (groupCount == 0 && program == null && directPlan == null && suffixPlan == null) {
            return EMPTY;
        }
        DirectCapturePlan plan = null;
        if (directPlan != null) {
            int[] code = java.util.Arrays.copyOfRange(directPlan, 1, directPlan.length);
            String[] literals = directPlanLiterals == null ? null : directPlanLiterals.split("\u0000", -1);
            plan = new DirectCapturePlan(directPlan[0], code, literals);
        }
        SuffixCapturePlan suffixes = suffixPlan == null ? null : SuffixCapturePlan.decode(suffixPlan);
        return new CaptureSupport(groupCount, program, plan, suffixes, leftmostLongest);
    }

    public int groupCount() {
        return groupCount;
    }

    int[] captures(String input, int start, int end, CaptureScratch scratch) {
        if (directPlan != null) {
            int[] caps = new int[2 * groupCount + 2];
            java.util.Arrays.fill(caps, -1);
            caps[0] = start;
            caps[1] = end;
            directPlan.resolve(input, caps);
            return caps;
        }
        if (suffixPlan != null) {
            int[] caps = new int[2 * groupCount + 2];
            java.util.Arrays.fill(caps, -1);
            caps[0] = start;
            caps[1] = end;
            suffixPlan.resolve(input, start, end, caps);
            return caps;
        }
        BoundedBacktracker bt = backtracker();
        if (bt != null && end - start <= bt.maxSpanLength()) {
            int[] caps = bt.matchAnchored(input, start, end, scratch);
            if (caps != null) {
                return padded(caps);
            }
        }
        return padded(machine().matchAnchored(input, start, end, scratch));
    }

    /**
     * The capture program only assigns registers for groups it can reach. A group that no path marks is reported
     * unset, but callers still index by the pattern's group count, so extend the machine's result when it is short.
     */
    private int[] padded(int[] caps) {
        if (caps == null) {
            return null;
        }
        int length = 2 * groupCount + 2;
        if (caps.length >= length) {
            return caps;
        }
        int[] result = new int[length];
        java.util.Arrays.fill(result, -1);
        System.arraycopy(caps, 0, result, 0, caps.length);
        return result;
    }

    /**
     * Allocates scratch for the matcher that will use this support. It is bare: whichever capture machine runs
     * fills in its own buffers on first use, so a plan-only or backtracker-only matcher never builds the Pike VM.
     */
    CaptureScratch newScratch() {
        if (directPlan != null || suffixPlan != null) {
            return null;
        }
        return new CaptureScratch();
    }

    private CaptureMachine machine() {
        CaptureMachine captureMachine = machine;
        if (captureMachine == null) {
            synchronized (this) {
                if (machine == null) {
                    RegexInstr[] program = decodedProgram();
                    machine = leftmostLongest ? new LeftmostLongestPikeVM(program) : new PikeVM(program);
                }
                captureMachine = machine;
            }
        }
        return captureMachine;
    }

    /**
     * The bounded backtracker is an optimization for leftmost-first matching. It is null when the program is too
     * large to bound its visited set or when another capture policy is in use; callers additionally check that the
     * match span fits its worst-case memory bound before using it.
     */
    private BoundedBacktracker backtracker() {
        if (enginesInitialized) {
            return backtracker;
        }
        synchronized (this) {
            if (!enginesInitialized) {
                if (!leftmostLongest && program != null) {
                    BoundedBacktracker candidate = new BoundedBacktracker(decodedProgram());
                    backtracker = candidate.maxSpanLength() >= 0 ? candidate : null;
                }
                enginesInitialized = true;
            }
        }
        return backtracker;
    }

    private RegexInstr[] decodedProgram() {
        RegexInstr[] program = decoded;
        if (program == null) {
            program = CaptureProgramCodec.decode(this.program);
            decoded = program;
        }
        return program;
    }
}
