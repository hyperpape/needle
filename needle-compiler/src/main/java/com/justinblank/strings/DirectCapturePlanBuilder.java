package com.justinblank.strings;

import com.justinblank.strings.RegexAST.*;

import static com.justinblank.strings.DirectCapturePlan.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Proves group boundaries from widths and disjoint alphabets within a match
 * span the DFA already found. Produces a {@link DirectCapturePlan} instruction
 * stream when every group can be pinned, or null when it cannot.
 *
 * <p>The match start and end are registers zero and one. A fixed-length part at
 * the edge of a concatenation pins its neighbor; otherwise a part's first
 * character alphabet that the preceding text cannot produce marks the unique
 * split. A repetition's captured iteration is the last one, at a distance the
 * body length fixes from the repetition's end.</p>
 */
final class DirectCapturePlanBuilder {
    private final List<String> literals = new ArrayList<>();
    private final List<Integer> code = new ArrayList<>();
    private int temporaryCount;

    static DirectCapturePlanBuilder build(Node node) {
        DirectCapturePlanBuilder builder = new DirectCapturePlanBuilder();
        if (!builder.emit(node, new Position(0, 0), new Position(1, 0))) {
            return null;
        }
        for (String literal : builder.literals) {
            if (literal.indexOf('\u0000') >= 0) {
                return null;
            }
        }
        return builder;
    }

    /** The encoded plan: {@code [temporaryCount, code...]}. */
    int[] encode() {
        int[] encoded = new int[code.size() + 1];
        encoded[0] = temporaryCount;
        for (int i = 0; i < code.size(); i++) {
            encoded[i + 1] = code.get(i);
        }
        return encoded;
    }

    /** The literal table joined by {@code \u0000}, or null when the plan uses none. */
    String literals() {
        return literals.isEmpty() ? null : String.join("\u0000", literals);
    }

    private boolean emit(Node node, Position start, Position end) {
        if (!hasGroups(node)) {
            return true;
        }
        if (node instanceof CaptureNode) {
            CaptureNode group = (CaptureNode) node;
            copy(start, 2 * group.captureIndex);
            copy(end, 2 * group.captureIndex + 1);
            return emit(group.node, start, end);
        }
        if (node instanceof Concatenation) {
            List<Node> parts = new ArrayList<>();
            flatten(node, parts);
            return emitParts(parts, 0, parts.size(), start, end);
        }
        if (node instanceof Union) {
            Union union = (Union) node;
            if (union.left.isFixedLength() && union.right.isFixedLength()
                    && union.left.minLength() != union.right.minLength()) {
                return emitGuarded(union.left, start, end, SKIP_UNLESS_LENGTH, union.left.minLength())
                        && emitGuarded(union.right, start, end, SKIP_UNLESS_LENGTH, union.right.minLength());
            }
            StringBuilder literal = new StringBuilder();
            if (literal(union.left, literal) && literal.length() > 0) {
                return emitLiteralChoice(union.left, union.right, literal.toString(), start, end);
            }
            literal.setLength(0);
            if (literal(union.right, literal) && literal.length() > 0) {
                BitSet first = new BitSet();
                characters(union.left, true, first);
                if (!first.get(literal.charAt(0))) {
                    return emitLiteralChoice(union.right, union.left, literal.toString(), start, end);
                }
            }
            return false;
        }
        if (node instanceof CountedRepetition) {
            CountedRepetition r = (CountedRepetition) node;
            return emitRepeat(r.node, r.min, r.max, start, end);
        }
        return emitRepeat(((Repetition) node).node, 0, -1, start, end);
    }

    private void copy(Position source, int groupSlot) {
        code.add(COPY);
        position(source);
        code.add(groupSlot);
    }

    private void position(Position pos) {
        code.add(pos.register);
        code.add(pos.offset);
    }

    private boolean emitParts(List<Node> parts, int first, int last, Position start, Position end) {
        while (first < last && parts.get(first).isFixedLength()) {
            Node node = parts.get(first++);
            Position boundary = start.plus(node.minLength());
            if (!emit(node, start, boundary)) {
                return false;
            }
            start = boundary;
        }
        while (first < last && parts.get(last - 1).isFixedLength()) {
            Node node = parts.get(--last);
            Position boundary = end.plus(-node.minLength());
            if (!emit(node, boundary, end)) {
                return false;
            }
            end = boundary;
        }
        if (first == last) {
            return true;
        }
        if (emitsOccurrence(parts.get(first))) {
            return emitOccurrence(parts, first, last, start, end);
        }
        if (emitsLast(parts, first, last)) {
            return emitLast(parts, first, last, start, end);
        }
        if (first + 1 == last) {
            return emit(parts.get(first), start, end);
        }
        if (parts.subList(first, last).stream().noneMatch(DirectCapturePlanBuilder::hasGroups)) {
            return true;
        }

        // A right-hand first character that the left cannot consume marks the unique split.
        // If the right is nullable, reaching the end without one marks an empty right span.
        BitSet firstOnRight = new BitSet();
        for (int i = first + 1; i < last; i++) {
            Node part = parts.get(i);
            characters(part, true, firstOnRight);
            if (part.minLength() > 0) {
                break;
            }
        }
        Node left = parts.get(first);
        BitSet leftAlphabet = new BitSet();
        characters(left, false, leftAlphabet);
        if (firstOnRight.intersects(leftAlphabet)) {
            return false;
        }
        Position boundary = scan(start, end, firstOnRight);
        return emit(left, start, boundary) && emitParts(parts, first + 1, last, boundary, end);
    }

    private Position scan(Position start, Position end, BitSet firstOnRight) {
        code.add(SCAN);
        position(start);
        position(end);
        Position result = new Position(2 + temporaryCount++, 0);
        code.add(result.register);
        int count = code.size();
        code.add(0);
        for (int low = firstOnRight.nextSetBit(0); low >= 0; ) {
            int next = firstOnRight.nextClearBit(low);
            code.add(low << 16 | (next - 1));
            low = firstOnRight.nextSetBit(next);
        }
        code.set(count, code.size() - count - 1);
        return result;
    }

    private int literalIndex(String literal) {
        int index = literals.indexOf(literal);
        if (index < 0) {
            index = literals.size();
            literals.add(literal);
        }
        return index;
    }

    private Position nth(Position anchor, String literal, int occurrence, boolean after) {
        code.add(NTH);
        position(anchor);
        code.add(literalIndex(literal));
        code.add(occurrence);
        code.add(after ? AFTER : 0);
        Position result = new Position(2 + temporaryCount++, 0);
        code.add(result.register);
        return result;
    }

    private Position last(Position before, String literal, boolean after) {
        code.add(LAST);
        position(before);
        code.add(literalIndex(literal));
        code.add(after ? AFTER : 0);
        Position result = new Position(2 + temporaryCount++, 0);
        code.add(result.register);
        return result;
    }

    /**
     * An exact counted repetition whose body is a single captured group that
     * always ends with a delimiter contributes one occurrence of it per
     * iteration, so the last iteration runs from just past the (min-1)-th
     * occurrence to just past the min-th. Writes the group and continues with
     * the boundary after it.
     */
    private boolean emitsOccurrence(Node candidate) {
        if (!(candidate instanceof CountedRepetition)) {
            return false;
        }
        CountedRepetition repeat = (CountedRepetition) candidate;
        if (repeat.min != repeat.max || repeat.min < 2 || !(repeat.node instanceof CaptureNode)) {
            return false;
        }
        CaptureNode group = (CaptureNode) repeat.node;
        if (hasGroups(group.node)) {
            return false;
        }
        String trailing = group.node.trailingLiteral();
        return !trailing.isEmpty() && group.node.excludesIgnoringTrailingLiteral(trailing.charAt(0));
    }

    private boolean emitOccurrence(List<Node> parts, int first, int last, Position start, Position end) {
        CountedRepetition repeat = (CountedRepetition) parts.get(first);
        CaptureNode group = (CaptureNode) repeat.node;
        String trailing = group.node.trailingLiteral();
        Position groupStart = nth(start, trailing, repeat.min - 1, true);
        Position boundary = nth(start, trailing, repeat.min, true);
        copy(groupStart, 2 * group.captureIndex);
        copy(boundary, 2 * group.captureIndex + 1);
        return emitParts(parts, first + 1, last, boundary, end);
    }

    /**
     * A captured head that can itself contain the literal separating it from the
     * rest ends at the last occurrence of that literal, because nothing after it
     * can contain the literal. Writes the group and continues at the separator.
     */
    private boolean emitsLast(List<Node> parts, int first, int last) {
        if (last - first < 2 || !(parts.get(first) instanceof CaptureNode)) {
            return false;
        }
        CaptureNode group = (CaptureNode) parts.get(first);
        if (hasGroups(group.node) || !(parts.get(first + 1) instanceof LiteralNode)) {
            return false;
        }
        String delimiter = ((LiteralNode) parts.get(first + 1)).getLiteral();
        if (delimiter.isEmpty() || group.node.excludes(delimiter.charAt(0))) {
            return false;
        }
        for (int i = first + 2; i < last; i++) {
            if (!parts.get(i).excludes(delimiter.charAt(0))) {
                return false;
            }
        }
        return true;
    }

    private boolean emitLast(List<Node> parts, int first, int last, Position start, Position end) {
        CaptureNode group = (CaptureNode) parts.get(first);
        String delimiter = ((LiteralNode) parts.get(first + 1)).getLiteral();
        Position boundary = last(end, delimiter, false);
        copy(start, 2 * group.captureIndex);
        copy(boundary, 2 * group.captureIndex + 1);
        return emitParts(parts, first + 1, last, boundary, end);
    }

    private boolean emitRepeat(Node body, int min, int max, Position start, Position end) {
        if (max == 0) {
            return true;
        }
        if (body.minLength() == 0) {
            return false;
        }
        if (max != 1 && (!body.isFixedLength() || !groupsAlwaysParticipate(body))) {
            // A group skipped in the final iteration can retain an earlier iteration's capture.
            return false;
        }
        int skip = -1;
        if (min == 0) {
            skip = guard(SKIP_IF_EMPTY, start, end, 0);
        }
        Position lastStart = max == 1 ? start : end.plus(-body.minLength());
        boolean supported = emit(body, lastStart, end);
        if (skip >= 0) {
            code.set(skip, code.size());
        }
        return supported;
    }

    private boolean emitLiteralChoice(Node literalArm, Node other, String literal, Position start, Position end) {
        int index = literals.size();
        literals.add(literal);
        return emitGuarded(literalArm, start, end, SKIP_UNLESS_LITERAL, index)
                && emitGuarded(other, start, end, SKIP_IF_LITERAL, index);
    }

    private static boolean literal(Node node, StringBuilder text) {
        if (node instanceof LiteralNode) {
            text.append(((LiteralNode) node).getLiteral());
            return true;
        }
        if (node instanceof CharRangeNode && ((CharRangeNode) node).range().isSingleCharRange()) {
            text.append(((CharRangeNode) node).range().getStart());
            return true;
        }
        if (node instanceof CaptureNode) {
            return literal(((CaptureNode) node).node, text);
        }
        if (node instanceof Concatenation) {
            Concatenation concat = (Concatenation) node;
            return literal(concat.head, text) && literal(concat.tail, text);
        }
        return false;
    }

    private boolean emitGuarded(Node node, Position start, Position end, int op, int operand) {
        if (!hasGroups(node)) {
            return true;
        }
        int skip = guard(op, start, end, operand);
        boolean supported = emit(node, start, end);
        code.set(skip, code.size());
        return supported;
    }

    private int guard(int opcode, Position start, Position end, int operand) {
        code.add(opcode);
        position(start);
        position(end);
        if (opcode != SKIP_IF_EMPTY) {
            code.add(operand);
        }
        int skip = code.size();
        code.add(0);
        return skip;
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

    private static boolean hasGroups(Node node) {
        if (node instanceof CaptureNode) {
            CaptureNode group = (CaptureNode) node;
            return group.captureIndex != 0 || hasGroups(group.node);
        }
        if (node instanceof Concatenation) {
            Concatenation concat = (Concatenation) node;
            return hasGroups(concat.head) || hasGroups(concat.tail);
        }
        if (node instanceof Union) {
            Union union = (Union) node;
            return hasGroups(union.left) || hasGroups(union.right);
        }
        if (node instanceof CountedRepetition) {
            return hasGroups(((CountedRepetition) node).node);
        }
        return node instanceof Repetition && hasGroups(((Repetition) node).node);
    }

    private static boolean groupsAlwaysParticipate(Node node) {
        if (!hasGroups(node)) {
            return true;
        }
        if (node instanceof CaptureNode) {
            return groupsAlwaysParticipate(((CaptureNode) node).node);
        }
        if (node instanceof Concatenation) {
            Concatenation concat = (Concatenation) node;
            return groupsAlwaysParticipate(concat.head) && groupsAlwaysParticipate(concat.tail);
        }
        if (node instanceof CountedRepetition) {
            CountedRepetition repeat = (CountedRepetition) node;
            return repeat.min > 0 && groupsAlwaysParticipate(repeat.node);
        }
        return false;
    }

    private static void characters(Node node, boolean firstOnly, BitSet result) {
        if (node instanceof LiteralNode) {
            String text = ((LiteralNode) node).getLiteral();
            int limit = firstOnly ? Math.min(1, text.length()) : text.length();
            for (int i = 0; i < limit; i++) {
                result.set(text.charAt(i));
            }
        }
        else if (node instanceof CharRangeNode) {
            CharRange range = ((CharRangeNode) node).range();
            result.set(range.getStart(), range.getEnd() + 1);
        }
        else if (node instanceof CaptureNode) {
            characters(((CaptureNode) node).node, firstOnly, result);
        }
        else if (node instanceof Concatenation) {
            Concatenation concat = (Concatenation) node;
            characters(concat.head, firstOnly, result);
            if (!firstOnly || concat.head.minLength() == 0) {
                characters(concat.tail, firstOnly, result);
            }
        }
        else if (node instanceof Union) {
            Union union = (Union) node;
            characters(union.left, firstOnly, result);
            characters(union.right, firstOnly, result);
        }
        else if (node instanceof CountedRepetition) {
            CountedRepetition repeat = (CountedRepetition) node;
            if (repeat.max != 0) {
                characters(repeat.node, firstOnly, result);
            }
        }
        else {
            characters(((Repetition) node).node, firstOnly, result);
        }
    }

    private static final class Position {
        final int register;
        final int offset;

        Position(int register, int offset) {
            this.register = register;
            this.offset = offset;
        }

        Position plus(int width) {
            return width == 0 ? this : new Position(register, offset + width);
        }
    }
}
