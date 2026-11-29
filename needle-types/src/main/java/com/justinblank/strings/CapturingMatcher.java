package com.justinblank.strings;

/**
 * A {@link Matcher} that supports capture groups. Generated matcher classes
 * implement this interface, so callers can rely on the capture accessors
 * without depending on the compiler.
 */
public interface CapturingMatcher extends Matcher {

    @Override
    int groupCount();

    @Override
    String group(int index);

    @Override
    int start(int index);

    @Override
    int end(int index);
}
