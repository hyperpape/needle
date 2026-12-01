package com.justinblank.strings.RegexAST;

import com.justinblank.strings.CharRange;
import com.justinblank.strings.Factorization;

import java.util.Optional;

public class CharRangeNode extends Node implements Comparable<CharRangeNode> {

    private final CharRange range;

    public CharRange range() {
        return range;
    }

    public CharRangeNode(CharRange range ) {
        this.range = range;
    }

    public CharRangeNode(char start, char end) {
        this(CharRange.of(start, end));
    }

    @Override
    public boolean excludes(char c) {
        return !range.inRange(c);
    }

    @Override
    public boolean excludesIgnoringTrailingLiteral(char c) {
        // A single-character range is entirely its own trailing character.
        return range.isSingleCharRange() || !range.inRange(c);
    }






    @Override
    public String trailingLiteral() {
        return range.isSingleCharRange() ? String.valueOf(range.getStart()) : "";
    }

    public int minLength() {
        return 1;
    }

    public Optional<Integer> maxLength() {
        return Optional.of(1);
    }

    @Override
    public Optional<LengthPolynomial> lengthPolynomial() {
        return Optional.of(LengthPolynomial.constant(1));
    }

    @Override
    protected int height() {
        return 0;
    }

    public Factorization bestFactors() {
        return Factorization.fromRange(this.range.getStart(), this.range.getEnd());
    }

    @Override
    public int compareTo(CharRangeNode o) {
        return range.compareTo(o.range);
    }

    public Node reversed() {
        return this;
    }

    @Override
    public String toString() {
        return "CharRangeNode{" +
                "range=" + range +
                '}';
    }
}
