package com.justinblank.strings.RegexAST;

import com.justinblank.strings.Factorization;


import java.util.Objects;
import java.util.Optional;

public class Repetition extends Node {

    public final Node node;

    public Repetition(Node node) {
        Objects.requireNonNull(node, "Cannot repeat nothing");
        this.node = node;
    }

    @Override
    public int countCaptures() {
        return node.countCaptures();
    }

    public int minLength() {
        return 0;
    }

    public Optional<Integer> maxLength() {
        return Optional.empty();
    }

    @Override
    public Optional<LengthPolynomial> lengthPolynomial() {
        return node.lengthPolynomial().flatMap(p -> p.multi(0, -1));
    }

    @Override
    public Optional<LengthFilter> lengthFilter() {
        return node.lengthFilter().flatMap(LengthFilter::repeat);
    }

    @Override
    protected int height() {
        return 1 + node.height();
    }

    @Override
    public Factorization bestFactors() {
        return Factorization.empty();
    }

    @Override
    public Node reversed() {
        return new Repetition(node.reversed());
    }



    @Override
    public boolean excludes(char c) {
        return node.excludes(c);
    }

    @Override
    public boolean excludesIgnoringTrailingLiteral(char c) {
        // A repetition can match the same character more than once, so nothing is a trailing-only occurrence.
        return node.excludes(c);
    }



    @Override
    public String trailingLiteral() {
        return "";
    }
}
