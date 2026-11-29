package com.justinblank.strings.RegexAST;

import com.justinblank.strings.Factorization;

import java.util.Objects;
import java.util.Optional;

/**
 * Marks a capturing group: node N with capture index k (1-based, in regex order)
 * is written CaptureNode(k, N). The node is transparent for matching purposes --
 * it contributes exactly what its child does -- but carries the group boundary so
 * that capture-aware matchers can record submatch spans.
 */
public class CaptureNode extends Node {

    public final int captureIndex;
    public final Node node;

    public CaptureNode(int captureIndex, Node node) {
        Objects.requireNonNull(node, "Cannot capture nothing");
        if (captureIndex < 1) {
            throw new IllegalArgumentException("Capture index must be positive, got " + captureIndex);
        }
        this.captureIndex = captureIndex;
        this.node = node;
    }

    @Override
    public int countCaptures() {
        return Math.max(captureIndex, node.countCaptures());
    }

    @Override
    public int minLength() {
        return node.minLength();
    }

    @Override
    public Optional<Integer> maxLength() {
        return node.maxLength();
    }

    @Override
    public Optional<LengthPolynomial> lengthPolynomial() {
        return node.lengthPolynomial();
    }

    @Override
    protected int height() {
        return 1 + node.height();
    }

    @Override
    public Factorization bestFactors() {
        // The wrapper is invisible to factorization; it only affects captures
        return node.bestFactors();
    }

    @Override
    public Node reversed() {
        return new CaptureNode(captureIndex, node.reversed());
    }



    @Override
    public boolean excludes(char c) {
        return node.excludes(c);
    }

    @Override
    public boolean excludesIgnoringTrailingLiteral(char c) {
        return node.excludesIgnoringTrailingLiteral(c);
    }



    @Override
    public String trailingLiteral() {
        return "";
    }

    @Override
    public String toString() {
        return "CaptureNode{index=" + captureIndex + ", node=" + node + '}';
    }
}
