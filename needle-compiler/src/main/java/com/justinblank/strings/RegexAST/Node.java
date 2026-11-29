package com.justinblank.strings.RegexAST;

import com.justinblank.strings.Factorization;

import java.util.Optional;

public abstract class Node {

    public abstract int minLength();

    /**
     * @return the maximum length string this node can match, if defined.
     * Unbouded repetitions have no maximum length.
     */
    public abstract Optional<Integer> maxLength();

    public boolean isFixedLength() {
        var maxLength = maxLength();
        return maxLength.map(integer -> integer.equals(minLength())).orElse(false);
    }

    /** The number of capturing groups in this subtree, including groups in unreachable expressions. */
    public int countCaptures() {
        return 0;
    }

    public abstract Optional<LengthPolynomial> lengthPolynomial();

    /**
     * @return a sound over-approximation of the lengths this node can match, using a disjunction to represent unions
     */
    public Optional<LengthFilter> lengthFilter() {
        return lengthPolynomial().flatMap(LengthFilter::of);
    }

    protected abstract int height();

    public abstract Factorization bestFactors();

    public abstract Node reversed();

    /** True when no string this node matches contains {@code c}. Conservative: false when unsure. */
    public boolean excludes(char c) {
        return false;
    }

    /**
     * True when the only {@code c} a match can contain is the node's own trailing character. Used to prove that the
     * delimiter between two nodes really is the first {@code c}, so an {@code indexOf} from the match start finds it.
     */
    public boolean excludesIgnoringTrailingLiteral(char c) {
        return false;
    }

    /** The required literal this node must match last, or the empty string when there is none. */
    public String trailingLiteral() {
        return "";
    }
}
