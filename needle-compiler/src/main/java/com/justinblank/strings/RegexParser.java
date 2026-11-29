package com.justinblank.strings;

import com.justinblank.strings.RegexAST.*;

import java.util.*;
import java.util.stream.Collectors;

class RegexParser {

    /**
     * The set of single character escapes not supported by this library that are recognized by the standard library.
     * Most of these should be supported in the future, but the backreferences will likely never be supported because
     * of limitations on efficiently matching them.
     */
    public static final char[] UNSUPPORTED_STANDARD_LIBRARY_ESCAPE_CHARACTERS = new char[]{'A', 'B', 'G', 'Q', 'R', 'X', 'Z', 'b', 'z', '1', '2', '3', '4', '5', '6', '7', '8', '9'};
    private static final String RELUCTANT_QUANTIFIERS_ARE_NOT_SUPPORTED = "Reluctant quantifiers are not supported";
    private static final String POSSESSIVE_QUANTIFIERS_ARE_NOT_SUPPORTED = "Possessive quantifiers are not supported";

    private int index = 0;
    private int charRangeDepth = 1;

    /**
     * Upper bound on single-character parser operations (reads and peeks). This
     * guarantees the parser terminates even on inputs where a parsing loop fails
     * to advance, at the cost of one counter increment per operation.
     */
    static final int MAX_PARSER_OPERATIONS = 1 << 25;
    private int operations = 0;
    private final boolean dotAll;
    private final boolean caseInsensitive;
    private final boolean unicodeCaseInsensitive;
    private final boolean unicodeCharacterClass;

    private static final String UNICODE_DIGITS;
    private static final String UNICODE_WHITE_SPACE;
    private static final String UNICODE_WORD;

    /*
     * From JDK:
     * return ALPHABETIC().union(ch -> ((((1 << Character.NON_SPACING_MARK) |
     *                                   (1 << Character.ENCLOSING_MARK) |
     *                                   (1 << Character.COMBINING_SPACING_MARK) |
     *                                   (1 << Character.DECIMAL_DIGIT_NUMBER) |
     *                                   (1 << Character.CONNECTOR_PUNCTUATION))
     *                                  >> Character.getType(ch)) & 1) != 0,
     *                          JOIN_CONTROL());
     */
    static {
        StringBuilder digitString = new StringBuilder();
        StringBuilder whiteSpaceString = new StringBuilder();
        StringBuilder unicodeWord = new StringBuilder();
        for (char candidate = 0; candidate < Character.MAX_VALUE; candidate++) {
            if (Character.isDigit(candidate)) {
                digitString.append(candidate);
            }
            if (Character.isWhitespace(candidate)) {
                whiteSpaceString.append(candidate);
            }
            if (Character.isAlphabetic(candidate) || ((((1 << Character.NON_SPACING_MARK) |
                                                       (1 << Character.ENCLOSING_MARK) |
                                                       (1 << Character.COMBINING_SPACING_MARK) |
                                                       (1 << Character.DECIMAL_DIGIT_NUMBER) |
                                                       (1 << Character.CONNECTOR_PUNCTUATION))
                                                      >> Character.getType(candidate)) & 1) != 0) {
                unicodeWord.append(candidate);
            }
        }
        UNICODE_DIGITS = digitString.toString();
        UNICODE_WHITE_SPACE = whiteSpaceString.toString();
        UNICODE_WORD = unicodeWord.toString();
    }

    private final String regex;
    private final Stack<Node> nodes = new Stack<>();
    private final Set<String> groupNames = new HashSet<>();
    /** Number of capturing groups opened so far; 1-based index of the next group. */
    private int groupCount = 0;
    /** Indices of currently-open capturing groups, innermost last. Parallel to LParenNode markers. */
    private final ArrayDeque<Integer> openCaptureGroups = new ArrayDeque<>();

    protected RegexParser(String regex, int flags) {
        this.regex = regex;
        this.dotAll = (flags & Pattern.DOTALL) != 0;
        this.caseInsensitive = (flags & Pattern.CASE_INSENSITIVE) != 0;
        this.unicodeCharacterClass = (flags & Pattern.UNICODE_CHARACTER_CLASS) != 0;
        if (unicodeCharacterClass) {
            unicodeCaseInsensitive = true;
        }
        else {
            this.unicodeCaseInsensitive = (flags & Pattern.UNICODE_CASE) != 0;
        }

    }

    public static Node parse(String regex) {
        return parse(regex, 0);
    }

    public static Node parse(String regex, int flags) {
        Objects.requireNonNull(regex, "regex string cannot be null");
        try {
            return new RegexParser(regex, flags)._parse();
        }
        catch (PatternSyntaxException e) {
            throw e;
        }
        catch (Exception e) {
            // Any other exception is a bug, wrap and rethrow
            throw new PatternSyntaxException("Unknown error while parsing regex '" + regex + "' ", e);
        }
    }

    private Node _parse() {
        while (index < regex.length()) {
            char c = takeChar();

            switch (c) {
                case '.':
                    if (dotAll) {
                        nodes.push(new CharRangeNode(CharRange.ALL_CHARS));
                    }
                    else {
                        nodes.push(Union.unorderedChoice(new CharRangeNode((char) 0, '\u0009'), Union.unorderedChoice(new CharRangeNode('\u000B', '\u000C'), new CharRangeNode('\u000E', '\uFFFF'))));
                    }
                    break;
                case '^':
                    throw parseError("'^' not supported yet");
                case '$':
                    throw parseError("'$' not supported yet");
                case '(':
                    nodes.push(LParenNode.getInstance());
                    if (peekString("?:")) {
                        takeChar();
                        takeChar();
                        // sentinel keeps this stack parallel to the LParenNode markers
                        openCaptureGroups.push(-1);
                    }
                    else {
                        if (peekString("?<")) {
                            takeChar();
                            takeChar();
                            consumeNamedGroup();
                        }
                        groupCount++;
                        openCaptureGroups.push(groupCount);
                    }
                    break;
                case '{':
                    if (nodes.isEmpty()) {
                        throw parseError("Found '{' at position " + index + " with no preceding regex.");
                    }
                    int left = consumeInt();
                    char next = takeChar();
                    if (next == '}') {
                        nodes.push(new CountedRepetition(nodes.pop(), left, left));
                        assertNoMultipleQuantifier();
                        if (peekChar('?')) {
                            throw parseError(RELUCTANT_QUANTIFIERS_ARE_NOT_SUPPORTED);
                        }
                        if (peekChar('+')) {
                            throw parseError(POSSESSIVE_QUANTIFIERS_ARE_NOT_SUPPORTED);
                        }
                        break;
                    }
                    else if (next != ',') {
                        throw parseError("Expected ',' at " + index + ", but found " + next);
                    }
                    int right;
                    if (peekChar('}')) {
                        // open-ended repetition, e.g. 'a{2,}' is equivalent to 'a{2}a*'
                        right = -1;
                    }
                    else {
                        right = consumeInt();
                    }
                    nodes.push(new CountedRepetition(nodes.pop(), left, right));
                    next = takeChar();
                    if (next != '}') {
                        throw parseError("Found unclosed brackets at position " + index);
                    }
                    if (peekChar('?')) {
                        throw parseError(RELUCTANT_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    if (peekChar('+')) {
                        throw parseError(POSSESSIVE_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    break;
                case '?':
                    if (nodes.isEmpty()) {
                        throw parseError("");
                    }
                    if (peekChar('?')) {
                        throw parseError(RELUCTANT_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    if (peekChar('+')) {
                        throw parseError(POSSESSIVE_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    assertNoMultipleQuantifier();
                    nodes.push(new CountedRepetition(nodes.pop(), 0, 1));
                    break;
                case '[':
                    buildCharSet().ifPresent(nodes::push);
                    break;
                case '+':
                    if (nodes.isEmpty()) {
                        throw parseError("Found '+' with no preceding regex");
                    }
                    if (peekChar('?')) {
                        throw parseError(RELUCTANT_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    if (peekChar('+')) {
                        throw parseError(POSSESSIVE_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    assertNoMultipleQuantifier();
                    Node lastNode = nodes.pop();
                    nodes.push(new CountedRepetition(lastNode, 1, -1));
                    break;
                case '*':
                    if (nodes.isEmpty()) {
                        throw parseError("Found '*' with no preceding regex");
                    }
                    if (peekChar('?')) {
                        throw parseError(RELUCTANT_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    if (peekChar('+')) {
                        throw parseError(POSSESSIVE_QUANTIFIERS_ARE_NOT_SUPPORTED);
                    }
                    assertNoMultipleQuantifier();
                    nodes.push(new Repetition(nodes.pop()));
                    break;
                case '|':
                    collapseLiterals();
                    Node last = nodes.pop();
                    nodes.push(Union.orderedChoice(last, null));
                    break;
                case '\\':
                    nodes.push(parseEscapeSequence());
                    break;
                case ')':
                    collapseParenNodes();
                    break;
                default:
                    if (caseInsensitive) {
                        if (unicodeCaseInsensitive) {
                            Set<Character> characters = new HashSet<>();
                            addCaseInsensitiveMatches(characters, c);
                            if (characters.size() > 1) {
                                Node union = null;
                                for (var caseChar : characters) {
                                    if (union == null) {
                                        union = LiteralNode.fromChar(caseChar);
                                    }
                                    else {
                                        union = Union.unorderedChoice(union, LiteralNode.fromChar(caseChar));
                                    }
                                }
                                nodes.push(union);
                            }
                            else {
                                var node = LiteralNode.fromChar(c);
                                nodes.push(node);
                            }
                        } else {
                            var node = LiteralNode.fromChar(c);
                            if ('A' <= c && c <= 'Z') {
                                char other = (char) (((int) c) + 32);
                                nodes.push(Union.unorderedChoice(node, LiteralNode.fromChar(other)));
                            } else if ('a' <= c && c <= 'z') {
                                char other = (char) (((int) c) - 32);
                                nodes.push(Union.unorderedChoice(node, LiteralNode.fromChar(other)));
                            } else {
                                nodes.push(node);
                            }
                        }
                    }
                    else {
                        nodes.push(LiteralNode.fromChar(c));
                    }
            }
        }
        if (nodes.isEmpty()) {
            return new LiteralNode("");
        }
        Node node = nodes.pop();
        if (node instanceof LParenNode) {
            throw parseError("Unbalanced '(' found at index=" + index);
        }
        while (!nodes.isEmpty()) {
            Node next = nodes.pop();
            if (next instanceof Union && ((Union) next).right == null) {
                Union union = (Union) next;
                node = Union.orderedChoice(union.left, node);
            }
            else if (next instanceof LiteralNode && node instanceof LiteralNode) {
                node = new LiteralNode(((LiteralNode) next).getLiteral() + ((LiteralNode) node).getLiteral());
            }
            else if (next instanceof LParenNode) {
                throw parseError("Unbalanced '(' found at index=" + index);
            }
            else {
                node = concatenate(next, node);
            }
        }
        // A trailing alternation bar leaves an empty right branch: 'a|' == 'a|<empty>'
        if (node instanceof Union && ((Union) node).right == null) {
            Union union = (Union) node;
            node = Union.orderedChoice(union.left, new LiteralNode(""));
        }
        // node = concatenateAllLiterals(node);
        return node;
    }

    private static void addCaseInsensitiveMatches(Set<Character> characters, char c) {
        characters.add(c);
        char lower = Character.toLowerCase(Character.toUpperCase(c));
        char candidate = Character.MIN_VALUE;
        if (lower != Character.toUpperCase(c)) {
            // TODO: this could probably be a lot faster--I'm told RE2 uses some precomputed ranges
            // to speed it up
            while (candidate < Character.MAX_VALUE) {
                if (lower == Character.toLowerCase(Character.toUpperCase(candidate))) {
                    characters.add(candidate);
                }
                candidate++;
            }
        }
    }

    private PatternSyntaxException parseError(String message) {
        return new PatternSyntaxException(message + ". Regex=" + regex);
    }

    private void collapseLiterals() {
        // An empty left branch ('|a' or '(|a)') contributes the empty string
        if (nodes.isEmpty() || nodes.peek() instanceof LParenNode) {
            nodes.push(new LiteralNode(""));
            return;
        }
        Node last = nodes.pop();

        while (!nodes.isEmpty()) {
            Node previous = nodes.peek();
            if (!(previous instanceof Union) && !(previous instanceof LParenNode)) {
                previous = nodes.pop();
                last = concatenate(previous, last);
            }
            else if (previous instanceof Union) {
                Union union = (Union) previous;
                if (union.right == null) {
                    nodes.pop();
                    last = Union.orderedChoice(union.left, last);
                }
                else {
                    last = Concatenation.concatenate(nodes.pop(), last);
                }
            }
            else if (previous instanceof LParenNode) {
                break;
            }
        }
        nodes.push(last);
    }

    private void collapseParenNodes() {
        assertNonEmpty("found unbalanced ')'");
        Node node = null;
        while (!(nodes.peek() instanceof LParenNode)) {
            Node previous = nodes.pop();
            if (node == null) {
                node = previous;
            }
            else if (previous instanceof Union) {
                Union union = (Union) previous;
                if (union.left != null && union.right != null) {
                    node = Concatenation.concatenate(union, node);
                    continue;
                }
                assertNonEmpty("found '|' with no preceding content");
                Node nextNext = nodes.peek();
                if (nextNext instanceof LParenNode) {
                    nodes.pop(); // Remove lParen
                    Node merged = Union.orderedChoice(union.left, node);
                    // resolve a pending empty right branch before wrapping in a capture
                    if (merged instanceof Union && ((Union) merged).right == null) {
                        Union u = (Union) merged;
                        merged = Union.orderedChoice(u.left, new LiteralNode(""));
                    }
                    Integer idx = openCaptureGroups.pollFirst();
                    nodes.push(idx != null && idx > 0 ? new CaptureNode(idx, merged) : merged);
                    return;
                }
                node = Union.orderedChoice(union.left, node);
            }
            else {
                node = concatenate(previous, node);
            }
            assertNonEmpty("found unbalanced ')'");
        }
        nodes.pop(); // remove the left paren
        Integer captureIndex = openCaptureGroups.pollFirst();
        if (node == null) {
            node = new LiteralNode(""); // this is needed for constructs like "()|abc"
        }
        // resolve a pending empty right branch ('(a|)') before wrapping in a capture
        if (node instanceof Union && ((Union) node).right == null) {
            Union u = (Union) node;
            node = Union.orderedChoice(u.left, new LiteralNode(""));
        }
        if (captureIndex != null && captureIndex > 0) {
            node = new CaptureNode(captureIndex, node);
        }
        nodes.push(node);
    }

    private Node concatenate(Node next, Node node) {
        if (next instanceof LiteralNode && node instanceof LiteralNode) {
            ((LiteralNode) next).append((LiteralNode) node);
            return next;
        }
        return Concatenation.concatenate(next, node);
    }

    private void assertNonEmpty(String s) {
        if (nodes.isEmpty()) {
            throw parseError(s);
        }
    }

    private Node parseEscapeSequence() {
        if (index >= regex.length()) {
            throw parseError("'\\' character with nothing following it at index" + (index - 1));
        }
        char c = takeChar();
        switch (c) {
            case 'a': {
                return new CharRangeNode('\u0007', '\u0007');
            }
            case 'A': {
                throw parseError("\\A not supported yet");
            }
            case 'B': {
                throw parseError("\\B not supported yet");
            }
            case 'b': {
                throw parseError("\\b not supported yet");
            }
            case 'c': {
                if (index >= regex.length()) {
                    throw parseError("'\\c' with no following character at index " + (index - 1));
                }
                char control = takeChar();
                // java.util.regex: \\cX denotes the character at code point X & 0x1F
                return new CharRangeNode((char) (control & 0x1F), (char) (control & 0x1F));
            }
            case 'd': {
                if (unicodeCharacterClass) {
                    return Union.ofChars(UNICODE_DIGITS);
                }
                else {
                    return new CharRangeNode('0', '9');
                }
            }
            case 'D': {
                if (unicodeCharacterClass) {
                    return Union.complement(UNICODE_DIGITS);
                }
                else {
                    return Union.complement(List.of(new CharRangeNode('0', '9')));
                }
            }
            case 'e': {
                return new CharRangeNode('\u001B', '\u001B');
            }
            case 'f': {
                return new CharRangeNode('\u000C', '\u000C');
            }
            case 'G': {
                throw parseError("\\G not supported yet");
            }
            case 'H': {
                return Union.complement(" \t\u00A0\u1680\u180e\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u202f\u205f\u3000");
            }
            case 'h': {
                return Union.ofChars(" \t\u00A0\u1680\u180e\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u202f\u205f\u3000");
            }
            case 'n': {
                return new CharRangeNode('\n', '\n');
            }
            case 'p': {
                throw parseError("\\p not supported yet");
            }
            case 'r': {
                return new CharRangeNode('\r', '\r');
            }
            case 's': {
                if (unicodeCharacterClass) {
                    return Union.ofChars(UNICODE_WHITE_SPACE);
                }
                else {
                    return Union.ofChars(" \t\n\u000B\f\r");
                }
            }
            case 'S': {
                if (unicodeCharacterClass) {
                    return Union.complement(UNICODE_WHITE_SPACE);
                }
                else {
                    return Union.complement(" \t\n\u000B\f\r");
                }
            }
            case 't': {
                return new CharRangeNode('\t', '\t');
            }
            case 'w': {
                if (unicodeCharacterClass) {
                    return Union.ofChars(UNICODE_WORD);
                }
                else {
                    var digits = new CharRangeNode('0', '9');
                    var alpha1 = new CharRangeNode('a', 'z');
                    var alpha2 = new CharRangeNode('A', 'Z');
                    var underscore = new CharRangeNode('_', '_');
                    return Union.unorderedChoice(digits, Union.unorderedChoice(underscore, Union.unorderedChoice(alpha1, alpha2)));
                }
            }
            case 'W': {
                if (unicodeCharacterClass) {
                    return Union.complement(UNICODE_WORD);
                }
                else {
                    var digits = new CharRangeNode('0', '9');
                    var alpha1 = new CharRangeNode('a', 'z');
                    var alpha2 = new CharRangeNode('A', 'Z');
                    var underscore = new CharRangeNode('_', '_');
                    return Union.complement(List.of(digits, underscore, alpha1, alpha2));
                }
            }
            case 'x': {
                return parseHexadecimal(2);
            }
            case 'u': {
                return parseHexadecimal(4);
            }
            case 'V': {
                return Union.complement("\n\u000B\f\r\u0085\u2028\u2029");
            }
            case 'v': {
                return Union.ofChars("\n\u000B\f\r\u0085\u2028\u2029");
            }
            case 'Z': {
                throw parseError("\\Z not supported yet");
            }
            case 'z': {
                throw parseError("\\z not supported yet");
            }
            case '0': {
                return parseOctal();
            }
            case '\\': {
                return new CharRangeNode('\\', '\\');
            }
            case '[': {
                if (charRangeDepth > 0) {
                    return new CharRangeNode('[', '[');
                }
            }
            case '|':
            case '(':
            case ')':
            case '$':
            case '*':
            case '?':
            case '+':
            case '{':
            case ':':
            case '^':
            case '.': {
                return new CharRangeNode(c, c);
            }
        }
        if (c >= '1' && c <= '9') {
            throw parseError("Can't parse \\" + c + ". Backreferences are not supported");
        }
        if (c < 'A') {
            return new CharRangeNode(c, c);
        }
        else if (c > 'Z' && c < 'a') {
            return new CharRangeNode(c, c);
        }
        else if (c > 'z') {
            return new CharRangeNode(c, c);
        }
        throw parseError("Escape with unrecognized escaped character: '" + c + "'");
    }

    private char takeChar() {
        if (++operations > MAX_PARSER_OPERATIONS) {
            throw parseError("Parser exceeded " + MAX_PARSER_OPERATIONS + " operations without completing, aborting");
        }
        return regex.charAt(index++);
    }

    private int consumeInt() {
        int initialIndex = index;
        try {
            while (index < regex.length()) {
                char next = regex.charAt(index);
                if (next < '0' || next > '9') {
                    String subString = regex.substring(initialIndex, index);
                    return Integer.parseInt(subString);
                }
                takeChar();
            }
        }
        catch (NumberFormatException e) {
            throw parseError("Expected number, found " + regex.substring(initialIndex, index) + " in regex " + regex);
        }
        throw parseError("Expected number, found " + regex.substring(initialIndex, index) + " in regex " + regex);
    }

    private Node parseOctal() {
        int count = 0;
        var str = new StringBuilder();
        while (count < 3 && peekOctal()) {
            if (count == 2 && str.charAt(0) > '3') {
                break;
            }
            var c = takeChar();
            count++;
            str.append(c);
        }
        if (count == 0) {
            throw parseError("Illegal octal escape at index " + (index - 1));
        }
        int i = Integer.decode("0" + str);
        return new CharRangeNode((char) i, (char) i);
    }

    /** Parses exactly {@code count} hex digits into a single-character node. */
    private Node parseHexadecimal(int count) {
        var str = new StringBuilder();
        while (str.length() < count && peekHex()) {
            var c = takeChar();
            str.append(c);
        }
        if (str.length() != count) {
            throw parseError("Wrong number of hex chars: " + str.length());
        }
        int i = Integer.decode("0x" + str);
        return new CharRangeNode((char) i, (char) i);
    }

    private Optional<Node> buildCharSet() {
        charRangeDepth++;
        Set<CharRange> ranges = new HashSet<>();
        Character last = null;
        int startingIndex = index;
        Node alternateNode = null;
        boolean complemented = false;
        // Per java.util.regex (and POSIX), a ']' immediately after '[' (or '[^')
        // is a literal rather than the end of the class.
        boolean firstClassCharacter = true;
        while (index < regex.length()) {
            char c = takeChar();
            if (c == '^' && index == startingIndex + 1 && firstClassCharacter) {
                complemented = true;
                continue;
            } else if (c == ']') {
                if (!firstClassCharacter || last != null) {
                    if (last != null) {
                        ranges.add(CharRange.of(last, last));
                    }
                    charRangeDepth--;
                    return finishCharSet(ranges, alternateNode, null, complemented);
                }
                else {
                    // a ']' immediately following '[' or '[^' is a literal
                    last = ']';
                }
            } else if (c == '-') {
                if (index == regex.length()) {
                    throw parseError("Unterminated character range");
                }
                else if (peekChar(']')) {
                    if (last != null) {
                        ranges.add(CharRange.of(last, last));
                    }
                    last = '-';
                    firstClassCharacter = false;
                    continue;
                }
                if (last == null) {
                    last = c;
                    firstClassCharacter = false;
                    continue;
                }
                char next = takeChar();
                if (next == '\\') {
                    if (peekChar('[')) {
                        next = takeChar();
                    }
                    else if (peekChar(']')) {
                        next = takeChar();
                    }
                    else if (peekChar('\\')) {
                        next = takeChar();
                    }
                }
                if (next < last) {
                    throw parseError("Start of range must be less than the end, start=" + last + ", end=" + next);
                }
                var range = CharRange.of(last, next);
                if (caseInsensitive) {
                    if (unicodeCaseInsensitive) {
                        Set<Character> characters = new HashSet<>();
                        for (char rangeChar = last; rangeChar <= next; rangeChar++) {
                            addCaseInsensitiveMatches(characters, rangeChar);
                        }
                        // This should get normalized later
                        for (char rangeChar : characters) {
                            ranges.add(CharRange.of(rangeChar, rangeChar));
                        }
                    } else {
                        if (next < 'A' || 'z' < last) {
                            ranges.add(range);
                        } else {
                            var upperCaseRange = range.intersection(CharRange.of('A', 'Z'));
                            var lowerCaseRange = range.intersection(CharRange.of('a', 'z'));
                            upperCaseRange.ifPresent(r -> {
                                ranges.add(r);
                                ranges.add(r.translate(32));
                            });
                            lowerCaseRange.ifPresent(r -> {
                                ranges.add(r);
                                ranges.add(r.translate(-32));
                            });
                            ranges.add(range);
                        }
                    }
                }
                else {
                    ranges.add(range);
                }
                last = null;
            } else if (c == '[') {
                if (last != null) {
                    ranges.add(CharRange.of(last, last));
                    last = null;
                }
                if (!ranges.isEmpty()) {
                    Node rangeNode = null;
                    for (var range : ranges) {
                        if (rangeNode == null) {
                            rangeNode = new CharRangeNode(range);
                        }
                        else {
                            rangeNode = Union.unorderedChoice(rangeNode, new CharRangeNode(range));
                        }
                    }
                    ranges.clear();
                    alternateNode = withAlternate(Optional.of(rangeNode), alternateNode).orElse(null);
                }
                int currentIndex = index;
                Optional<Node> maybeNode = buildCharSet();
                if (maybeNode.isEmpty()) {
                    throw parseError("Unbalanced [ token at index=" + currentIndex);
                }
                if (peekChar(']')) {
                    takeChar();
                    charRangeDepth--;
                    return finishCharSet(ranges, alternateNode, maybeNode.orElse(null), complemented);
                }
                else {
                    alternateNode = withAlternate(maybeNode, alternateNode).orElse(null);
                }
            } else if (c == '\\') {
                char next;
                if (peekChar('[') || peekChar(']') || peekChar('\\')) {
                    next = takeChar();
                    ranges.add(CharRange.of(next, next));
                    last = next;
                }
                else {
                    alternateNode = withAlternate(Optional.ofNullable(alternateNode), parseEscapeSequence()).orElse(null);
                }
            } else {
                if (last != null) {
                    ranges.add(CharRange.of(last, last));
                }
                last = c;
            }
            firstClassCharacter = false;
        }
        throw parseError("Parsing failed, unmatched [");
    }

    private Optional<Node> finishCharSet(Set<CharRange> ranges, Node alternateNode, Node extra, boolean complemented) {
        if (!complemented) {
            Optional<Node> node = buildNode(ranges, false);
            node = withAlternate(node, extra);
            return withAlternate(node, alternateNode);
        }
        Set<CharRange> all = new HashSet<>(ranges);
        collectRanges(alternateNode, all);
        collectRanges(extra, all);
        return buildNode(all, true);
    }

    private Optional<Node> withAlternate(Optional<Node> node, Node alternate) {
        var union = node.map(n -> {
            if (alternate != null) {
                return Union.unorderedChoice(alternate, n);
            } else {
                return n;
            }
        }).orElse(alternate);
        return Optional.ofNullable(union);
    }

    private void collectRanges(Node node, Set<CharRange> ranges) {
        if (node == null) {
            return;
        }
        else if (node instanceof CharRangeNode) {
            ranges.add(((CharRangeNode) node).range());
        }
        else if (node instanceof Union) {
            var union = (Union) node;
            collectRanges(union.left, ranges);
            collectRanges(union.right, ranges);
        }
        else {
            throw new IllegalStateException("Cannot add node to character class: " + node);
        }
    }

    private Optional<Node> buildNode(Set<CharRange> ranges, boolean complemented) {
        if (ranges.isEmpty()) {
            return Optional.empty();
        } else if (ranges.size() == 1) {
            CharRange range = ranges.iterator().next();
            CharRangeNode rangeNode = new CharRangeNode(range);
            if (complemented) {
                return Optional.of(Union.complement(List.of(rangeNode)));
            }
            return Optional.of(rangeNode);
        } else {
            return Optional.of(buildRanges(ranges, complemented));
        }
    }

    private Node buildRanges(Set<CharRange> ranges, boolean complemented) {
        List<CharRange> sortedCharRanges = CharRange.compact(new ArrayList<>(ranges));
        if (sortedCharRanges.size() == 1) {
            CharRangeNode rangeNode = new CharRangeNode(sortedCharRanges.get(0));
            if (complemented) {
                return Union.complement(List.of(rangeNode));
            }
            return rangeNode;
        } else {
            if (complemented) {
                return Union.complement(sortedCharRanges.stream().map(CharRangeNode::new).collect(Collectors.toList()));
            }
            CharRangeNode first = new CharRangeNode(sortedCharRanges.get(0));
            CharRangeNode second = new CharRangeNode(sortedCharRanges.get(1));
            Node node = Union.unorderedChoice(first, second);
            for (int i = 2; i < sortedCharRanges.size(); i++) {
                node = Union.unorderedChoice(node, new CharRangeNode(sortedCharRanges.get(i)));
            }
            return node;
        }
    }

    private Optional<String> consumeNamedGroup() {
        StringBuilder name = new StringBuilder();
        while (index < regex.length()) {
            char c = takeChar();
            if ('A' <= c && c <= 'Z' || 'a' <= c && c <= 'z' || '0' <= c && c <= '9') {
                name.append(c);
            }
            else if (c == '>') {
                String groupName = name.toString();
                if (groupName.isEmpty() || !('A' <= groupName.charAt(0) && groupName.charAt(0) <= 'Z'
                    || 'a' <= groupName.charAt(0) && groupName.charAt(0) <= 'z')) {
                    throw parseError("named capturing group '" + groupName + "' does not start with a Latin letter");
                }
                if (!groupNames.add(groupName)) {
                    throw parseError("Cannot capture groups with the same name: '" + groupName + "'");
                }
                return Optional.of(groupName);
            }
            else {
                throw parseError("named capturing group is missing trailing '>'");
            }
        }
        throw parseError("named capturing group is missing trailing '>'");
    }

    private boolean peekString(String s) {
        countOperation();
        return regex.indexOf(s, index) == index;
    }

    private boolean peekChar(char c) {
        countOperation();
        return (index < regex.length() && regex.charAt(index) == c);
    }

    /** Counts a parser operation, throwing if the total exceeds {@link #MAX_PARSER_OPERATIONS}. */
    private void countOperation() {
        if (++operations > MAX_PARSER_OPERATIONS) {
            throw parseError("Parser exceeded " + MAX_PARSER_OPERATIONS + " operations without completing, aborting");
        }
    }

    /**
     * Rejects a second greedy quantifier applied directly to a quantified node
     * ('a**', 'a+*', 'a?*', 'a{2}*'), which java.util.regex rejects with a
     * "multiple repetition" error. Reluctant/possessive modifiers have already
     * been consumed when this runs.
     */
    private void assertNoMultipleQuantifier() {
        if (peekChar('*')) {
            throw parseError("Multiple repetition");
        }
    }

    private boolean peekOctal() {
        if (index < regex.length()) {
            char c = regex.charAt(index);
            return c >= '0' && c <= '7';
        }
        return false;
    }

    private boolean peekHex() {
        if (index < regex.length()) {
            char c = regex.charAt(index);
            if (isHexChar(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHexChar(char c) {
        if (c >= '0' && c <= '9') {
            return true;
        }
        if (c >= 'A' && c <= 'F') {
            return true;
        }
        if (c >= 'a' && c <= 'f') {
            return true;
        }
        return false;
    }
}
