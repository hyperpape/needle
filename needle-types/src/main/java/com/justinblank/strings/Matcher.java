package com.justinblank.strings;

/**
 * An object construct
 */
public interface Matcher {

    /**
     * Determine whether a string is completely matched by a regex.
     *
     * Given the regex 'abc',
     * @return
     */
    boolean matches();

    // TODO: this is a really weird interface
    boolean containedIn();

    boolean find();

    boolean find(int start, int end);

    int start();

    int end();

    /** Number of capturing groups in the pattern (group 0 is the whole match). */
    default int groupCount() {
        throw new UnsupportedOperationException("captures not supported by this matcher");
    }

    /** The subsequence captured by group {@code index}; null if it did not participate in the match. */
    default String group(int index) {
        throw new UnsupportedOperationException("captures not supported by this matcher");
    }

    /** Start offset of group {@code index}, or -1 if it did not participate. */
    default int start(int index) {
        throw new UnsupportedOperationException("captures not supported by this matcher");
    }

    /** End offset of group {@code index}, or -1 if it did not participate. */
    default int end(int index) {
        throw new UnsupportedOperationException("captures not supported by this matcher");
    }
}
