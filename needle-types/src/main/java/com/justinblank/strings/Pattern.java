package com.justinblank.strings;

public interface Pattern {

    /**
     * When passed, a '.' character in the regex will match the newline character. Otherwise, the '.' matches all
     * characters except '\n'.
     */
    int DOTALL = java.util.regex.Pattern.DOTALL;

    /**
     * Enables case insensitive matching for ASCII characters.
     */
    int CASE_INSENSITIVE = java.util.regex.Pattern.CASE_INSENSITIVE;

    /**
     * Enables case insensitive matching for Unicode characters, if case insensitive matching is enabled. Does nothing by itself.
     */
    int UNICODE_CASE = java.util.regex.Pattern.UNICODE_CASE;

    int UNICODE_CHARACTER_CLASS = java.util.regex.Pattern.UNICODE_CHARACTER_CLASS;

    /**
     * By default, trying to find the regex (sam|samwise) in the string "samwise" will find "sam" but with the leftmost
     * longest flag, it will match "samwise". Capturing groups are disambiguated with leftmost-longest priorities, following RE2/Go's
     * {@code Longest} mode.
     *
     * The default behavior of not setting this flag (aka "leftmost first") matches the JDK implementation.
     */
    int LEFTMOST_LONGEST = 0x800000;

    int ALL_FLAGS = DOTALL | CASE_INSENSITIVE | UNICODE_CASE | LEFTMOST_LONGEST | UNICODE_CHARACTER_CLASS;

    Matcher matcher(String s);
}
