package com.justinblank.strings.RegexAST;

import com.justinblank.strings.Factorization;


import java.util.Objects;
import java.util.Optional;

public class CountedRepetition extends Node {
    public final Node node;
    public final int min;
    public final int max;

    public CountedRepetition(Node node, int min, int max) {
        Objects.requireNonNull(node, "Cannot repeat nothing");
        if (max != -1 && min > max) {
            throw new IllegalArgumentException("Repetition with range of " + min + "," + max + " is invalid");
        }
        this.node = node;
        this.min = min;
        this.max = max;
    }

    @Override
    public int countCaptures() {
        return node.countCaptures();
    }

    public int minLength() {
        return min * node.minLength();
    }

    public Optional<Integer> maxLength() {
        if (max == -1) {
            return Optional.empty();
        }
        return node.maxLength().map(n -> n * max);
    }

    @Override
    public Optional<LengthPolynomial> lengthPolynomial() {
        var inner = node.lengthPolynomial();
        return inner.flatMap(p -> {
            if (min == max) {
                return Optional.of(p.times(min));
            }
            else {
                return p.multi(min, max);
            }
        });
    }

    @Override
    public Optional<LengthFilter> lengthFilter() {
        return node.lengthFilter().flatMap(f -> f.repeatCount(min, max));
    }

    @Override
    protected int height() {
        return 1 + node.height();
    }

    @Override
    public Factorization bestFactors() {
        return node.bestFactors().countedRepetition(min, max);
    }

    @Override
    public Node reversed() {
        return new CountedRepetition(node.reversed(), min, max);
    }





    @Override
    public boolean excludes(char c) {
        return node.excludes(c);
    }

    @Override
    public boolean excludesIgnoringTrailingLiteral(char c) {
        if (max != 1) {
            // Earlier iterations can contribute the same character, so only a fully excluded character is safe.
            return node.excludes(c);
        }
        return node.excludesIgnoringTrailingLiteral(c);
    }



    @Override
    public String trailingLiteral() {
        return min >= 1 ? node.trailingLiteral() : "";
    }
}
