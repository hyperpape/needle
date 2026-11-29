# Needle

![Badge](https://www.repostatus.org/badges/latest/active.svg)

Needle is a fast regular expression library for the JVM.

It works by compiling regular expressions to Deterministic Finite
Automata (DFA) (meaning that the regular expressions are
[non-backtracking](https://swtch.com/~rsc/regexp/regexp1.html)), and
then compiles them those to JVM ByteCode. Each regex becomes a
separate JVM class.

See also a more complete description of the [architecture and optimizations](architectureandoptimizations.md).

### Status

Needle is not feature complete, but supports a significant portion of
the standard library syntax for regular expressions and performs well
on them. Potential users should probably precompile a static set of
regexes, test them for your use cases, and verify that they perform
well.

### Usage

The library generates a pair of classes for each regex:a `Pattern`
(`com.justinblank.strings.Pattern`, not `java.util.regex.Pattern`),
and a `Matcher` (`com.justinblank.strings.Matcher`, not
`java.util.regex.Matcher`).

These classes can either be created at runtime, when including the
`needle-compiler` jar, or saved into a classfile which can be included
in an application's classpath with the `needle-types` library.

#### Runtime Creation

Each call to `DFACompiler.compile` will create a new class.

```java
static final Pattern URL_PATTERN = DFACompiler.compile("http://.+", "OverSimplifiedURLMatcher");

Matcher matcher = URL_PATTERN.matcher("http://www.google.com");

assertTrue(matcher.matches());

assertTrue(matcher.containedIn());

assertTrue(matcher.find());

assertEquals(0,matcher.start());

assertEquals(21,matcher.end());
```

#### Precompilation

At build time, we can create a classfile and write it to the filesystem:

```java
Precompile.precompile("http://.+","OversimplifiedURLMatcher",somedirectory.getAbsolutePath());
```

At run-time, we can construct our class and build a matcher:

```java
Pattern pattern = new OversimplifiedURLMatcher();
Matcher matcher = pattern.matcher("http://www.google.com");

assertTrue(matcher.matches());
```

See `Pattern` for the supported operations.

### Compatibility and Syntax

This library attempts to match the standard library syntax for all
supported operations. For any regex, the results of using this library should
be the same as the standard library, or a `RegexSyntaxException` should be
raised during parsing. Any other discrepancies should be reported as a bug.

Capturing groups are supported: `Matcher.group`, `groupCount`, and the
`start(int)`/`end(int)` accessors report the spans captured by a match.
Named captures and non-capturing groups are both supported syntax.
Lookahead and lookbehind are not currently supported. Backreferences are
unlikely to ever be supported.

Inline flags are not yet supported.

The following character classes are supported:

    \a, \d, \D, \e, \f, \h, \H, \s, \S, \t, \w, \W, \x, \v, \V, \.

Reluctant and possessive quantifiers are not supported. 

### Unicode

The library supports searching against any string, however the needles
that we search for are currently limited to the [Basic Multilingual
Plane](https://en.wikipedia.org/wiki/Plane_(Unicode)#Basic_Multilingual_Plane),
meaning some emoji, rare characters, and historical scripts are not
supported.

Testing of non-ascii regexes is currently less comprehensive.

### Java versions

The compiler requires Java 11. Generated classes should work with Java 8.
