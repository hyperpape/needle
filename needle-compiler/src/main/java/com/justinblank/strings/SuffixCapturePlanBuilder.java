package com.justinblank.strings;

import com.justinblank.strings.RegexAST.*;

import java.util.ArrayList;
import java.util.List;

/**
 * Recognizes a concatenation of unbounded character-class fields separated by
 * literal delimiters. The delimiter may also occur inside a field, so the split
 * is decided at match time by {@link SuffixCapturePlan}. Returns null unless the
 * whole pattern has the {@code field delim field … field} shape.
 */
final class SuffixCapturePlanBuilder {

    static int[] build(Node node) {
        List<Node> parts = new ArrayList<>();
        flatten(node, parts);
        if (parts.size() < 3 || parts.size() % 2 == 0) {
            return null;
        }
        List<Integer> encoded = new ArrayList<>();
        encoded.add(parts.size() / 2 + 1);
        for (int i = 0; i < parts.size(); i += 2) {
            Node field = parts.get(i);
            int group = 0;
            if (field instanceof CaptureNode) {
                group = ((CaptureNode) field).captureIndex;
                field = ((CaptureNode) field).node;
            }
            int minimum = 0;
            if (field instanceof Repetition) {
                field = ((Repetition) field).node;
            }
            else if (field instanceof CountedRepetition && ((CountedRepetition) field).max == -1) {
                minimum = ((CountedRepetition) field).min;
                field = ((CountedRepetition) field).node;
            }
            else {
                return null;
            }
            List<CharRange> ranges = new ArrayList<>();
            if (!collectRanges(field, ranges)) {
                return null;
            }
            String delimiter = "";
            if (i + 1 < parts.size()) {
                Node next = parts.get(i + 1);
                if (!(next instanceof LiteralNode) || ((LiteralNode) next).getLiteral().isEmpty()) {
                    return null;
                }
                delimiter = ((LiteralNode) next).getLiteral();
            }
            ranges = CharRange.compact(ranges);
            encoded.add(group);
            encoded.add(minimum);
            encoded.add(ranges.size());
            for (CharRange range : ranges) {
                encoded.add((int) range.getStart());
                encoded.add((int) range.getEnd());
            }
            encoded.add(delimiter.length());
            for (int j = 0; j < delimiter.length(); j++) {
                encoded.add((int) delimiter.charAt(j));
            }
        }
        int[] result = new int[encoded.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = encoded.get(i);
        }
        return result;
    }

    private static void flatten(Node node, List<Node> parts) {
        if (node instanceof Concatenation) {
            Concatenation concat = (Concatenation) node;
            flatten(concat.head, parts);
            flatten(concat.tail, parts);
        }
        else {
            parts.add(node);
        }
    }

    private static boolean collectRanges(Node node, List<CharRange> ranges) {
        if (node instanceof CharRangeNode) {
            ranges.add(((CharRangeNode) node).range());
            return true;
        }
        if (node instanceof LiteralNode && ((LiteralNode) node).getLiteral().length() == 1) {
            char c = ((LiteralNode) node).getLiteral().charAt(0);
            ranges.add(CharRange.of(c, c));
            return true;
        }
        if (node instanceof Union) {
            Union union = (Union) node;
            return collectRanges(union.left, ranges) && collectRanges(union.right, ranges);
        }
        return false;
    }
}
