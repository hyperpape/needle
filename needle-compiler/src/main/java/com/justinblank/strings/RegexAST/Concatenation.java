package com.justinblank.strings.RegexAST;

import com.justinblank.strings.Factorization;

import java.util.Objects;
import java.util.Optional;

public class Concatenation extends Node {

    public final Node head;
    public final Node tail;

    public Concatenation(Node head, Node tail) {
        Objects.requireNonNull(head, "Cannot concatenate nothing");
        Objects.requireNonNull(tail, "Cannot concatenate nothing");
        this.head = head;
        this.tail = tail;
    }

    public static Node concatenate(Node head, Node tail) {
        if (head instanceof LiteralNode && tail instanceof LiteralNode) {
            var literalHead = (LiteralNode) head;
            var literalTail = (LiteralNode) tail;
            literalHead.append(literalTail);
            return literalHead;
        }
        else if (head instanceof LiteralNode && tail instanceof Concatenation) {
            var literalHead = (LiteralNode) head;
            var concatenatedTail = (Concatenation) tail;
            if (concatenatedTail.head instanceof LiteralNode) {
                literalHead.append((LiteralNode) concatenatedTail.head);
                return new Concatenation(literalHead, concatenatedTail.tail);
            }
        }
        return new Concatenation(head, tail);
    }

    @Override
    public int countCaptures() {
        return Math.max(head.countCaptures(), tail.countCaptures());
    }

    public int minLength() {
        return head.minLength() + tail.minLength();
    }

    public Optional<Integer> maxLength() {
        return head.maxLength().flatMap(n -> tail.maxLength().map(m -> m + n));
    }

    @Override
    public Optional<LengthPolynomial> lengthPolynomial() {
        return head.lengthPolynomial().flatMap(h -> tail.lengthPolynomial().map(h::plus));
    }

    @Override
    public Optional<LengthFilter> lengthFilter() {
        return head.lengthFilter().flatMap(h -> tail.lengthFilter().flatMap(h::plus));
    }

    @Override
    protected int height() {
        return 1 + Math.max(head.height(), tail.height());
    }

    public Factorization bestFactors() {
        Factorization left = head.bestFactors();
        Factorization right = tail.bestFactors();
        left.concatenate(right);
        return left;
    }

    @Override
    public Node reversed() {
        return new Concatenation(tail.reversed(), head.reversed());
    }





    @Override
    public boolean excludes(char c) {
        return head.excludes(c) && tail.excludes(c);
    }

    @Override
    public boolean excludesIgnoringTrailingLiteral(char c) {
        if (tail.trailingLiteral().indexOf(c) >= 0) {
            return head.excludes(c) && tail.excludesIgnoringTrailingLiteral(c);
        }
        return head.excludes(c) && tail.excludes(c);
    }



    @Override
    public String trailingLiteral() {
        return tail.trailingLiteral();
    }


}
