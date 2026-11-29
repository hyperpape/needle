package com.justinblank.strings;

/**
 * Shared capture bookkeeping for generated matcher classes.
 *
 * <p>Generated classes implement {@link #matchesImpl()}, {@link #findImpl()},
 * {@link #findImpl(int, int)}, {@link #containedInImpl()}, {@link #startImpl()},
 * and {@link #endImpl()}. This class owns the public {@link Matcher} methods so
 * that the capture cache is invalidated consistently after every search.</p>
 */
public abstract class AbstractCapturingMatcher implements CapturingMatcher {

    private final String input;
    private final CaptureSupport captureSupport;
    private int matchStart = -1;
    private int matchEnd = -1;
    private int[] captures;
    private CaptureScratch captureScratch;

    protected AbstractCapturingMatcher(String input, CaptureSupport captureSupport) {
        this.input = input;
        this.captureSupport = captureSupport;
    }

    protected abstract boolean matchesImpl();

    protected abstract boolean containedInImpl();

    protected abstract boolean findImpl();

    protected abstract boolean findImpl(int start, int end);

    protected abstract int startImpl();

    protected abstract int endImpl();

    @Override
    public final boolean matches() {
        boolean result = matchesImpl();
        if (result) {
            matchStart = 0;
            matchEnd = input.length();
        }
        else {
            matchStart = -1;
            matchEnd = -1;
        }
        captures = null;
        return result;
    }

    @Override
    public final boolean containedIn() {
        // like the previous wrapper: this must not go through find(), which
        // would consume the next match from the generated search state
        return containedInImpl();
    }

    @Override
    public final boolean find() {
        boolean result = findImpl();
        recordFind(result);
        return result;
    }

    @Override
    public final boolean find(int start, int end) {
        boolean result = findImpl(start, end);
        recordFind(result);
        return result;
    }

    private void recordFind(boolean found) {
        if (found) {
            matchStart = startImpl();
            matchEnd = endImpl();
        }
        else {
            matchStart = -1;
            matchEnd = -1;
        }
        captures = null;
    }

    @Override
    public int start() {
        return matchStart >= 0 ? matchStart : startImpl();
    }

    @Override
    public int end() {
        return matchEnd >= 0 ? matchEnd : endImpl();
    }

    @Override
    public int groupCount() {
        return captureSupport.groupCount();
    }

    @Override
    public String group(int index) {
        requireValidGroup(index);
        if (index == 0) {
            return input.substring(matchStart, matchEnd);
        }
        int[] groups = captures();
        int start = groups[2 * index];
        int end = groups[2 * index + 1];
        if (start < 0 || end < 0) {
            return null;
        }
        return input.substring(start, end);
    }

    @Override
    public int start(int index) {
        requireValidGroup(index);
        if (index == 0) {
            return matchStart;
        }
        return captures()[2 * index];
    }

    @Override
    public int end(int index) {
        requireValidGroup(index);
        if (index == 0) {
            return matchEnd;
        }
        return captures()[2 * index + 1];
    }

    /**
     * Mirrors {@link java.util.regex.Matcher}: a missing match is reported before an out-of-range group,
     * with an {@link IndexOutOfBoundsException} for the latter.
     */
    private void requireValidGroup(int index) {
        requireMatch();
        if (index < 0 || index > groupCount()) {
            throw new IndexOutOfBoundsException("No group " + index);
        }
    }

    private int[] captures() {
        if (captures == null) {
            requireMatch();
            if (captureScratch == null) {
                captureScratch = captureSupport.newScratch();
            }
            captures = captureSupport.captures(input, matchStart, matchEnd, captureScratch);
        }
        return captures;
    }

    private void requireMatch() {
        if (matchStart < 0) {
            throw new IllegalStateException("No match found");
        }
    }
}
