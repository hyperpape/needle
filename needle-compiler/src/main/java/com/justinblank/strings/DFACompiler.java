package com.justinblank.strings;

import org.apache.commons.lang3.StringUtils;
import com.justinblank.classcompiler.ClassBuilder;
import com.justinblank.classcompiler.ClassCompiler;
import com.justinblank.classcompiler.Method;
import com.justinblank.classloader.MyClassLoader;
import com.justinblank.strings.RegexAST.LengthFilter;
import com.justinblank.strings.RegexAST.Node;
import com.justinblank.strings.RegexAST.CaptureNode;
import com.justinblank.strings.RegexAST.Concatenation;
import com.justinblank.strings.RegexAST.CountedRepetition;
import com.justinblank.strings.RegexAST.Repetition;
import com.justinblank.strings.RegexAST.Union;

import java.util.*;

import static org.objectweb.asm.Opcodes.*;

public class DFACompiler {

    public static Pattern compile(String regex, String className) {
        var compilerOptions = new CompilerOptions(0, CharacterDistribution.DEFAULT, DebugOptions.none());
        return compile(regex, className, compilerOptions);
    }

    public static Pattern compile(String regex, String className, int flags) {
        return compile(regex, className, CompilerOptions.fromFlags(flags));
    }

    public static Pattern compile(String regex, String className, CompilerOptions options) {
        if (options.debugOptions.isDebug()) {
            System.out.println("Compiling " + className + "(" + regex + ")");
        }
        byte[] classBytes = compileToBytes(regex, className, options);
        try {
            Class<?> matcherClass = MyClassLoader.getInstance().loadClass(className, classBytes);
            Class<? extends Pattern> c = createPatternClass(className, (Class<? extends Matcher>) matcherClass);
            return (Pattern) c.getDeclaredConstructors()[0].newInstance();
        } catch (Throwable t) {
            throw new PatternClassCompilationException("Failed to compile pattern from regex '" + regex + "'", t);
        }
    }

    public static byte[] compileToBytes(String regex, String className, int flags) {
        var compilerOptions = new CompilerOptions(flags, CharacterDistribution.DEFAULT, DebugOptions.none());

        return compileToBytes(regex, className, compilerOptions);
    }

    public static byte[] compileToBytes(String regex, String className, CompilerOptions options) {
        try {
            Objects.requireNonNull(className, "name cannot be null");
            DFAs dfas = buildDFAs(regex, options);

            var builder = new DFAClassBuilder(className, dfas, options);
            builder.initMethods();
            ClassCompiler compiler = new ClassCompiler(builder, options.debugOptions.isDebug(), System.out);
            byte[] classBytes = compiler.generateClassAsBytes();
            return classBytes;
        }
        catch (Exception e) {
            throw new PatternClassCompilationException("Failed to create pattern class for regex '" + regex + "'", e);
        }
    }

    static DFAs buildDFAs(String regex, CompilerOptions options) {
        Node node = RegexParser.parse(regex, options.flags);
        Factorization factorization = Factorization.buildFactorization(node);
        LengthFilter lengthFilter = node.lengthFilter().orElse(null);

        boolean leftmostLongest = (options.flags & Pattern.LEFTMOST_LONGEST) == Pattern.LEFTMOST_LONGEST;

        int groupCount = node.countCaptures();
        int[] captureProgram = null;
        if (groupCount > 0) {
            RegexInstr[] captureInstrs = leftmostLongest
                    ? RegexInstrBuilder.createLeftmostLongestTaggedNFA(node)
                    : RegexInstrBuilder.createTaggedNFA(node);
            captureProgram = CaptureProgramCodec.encode(captureInstrs);
        }

        NFA forwardNFA = new NFA(RegexInstrBuilder.createNFA(node, leftmostLongest));
        NFA reversedNFA = new NFA(RegexInstrBuilder.createNFA(node.reversed(), leftmostLongest));

        DFA dfa = NFAToDFACompiler.compile(forwardNFA, ConversionMode.BASIC, options.debugOptions.printDFAs);
        DFA containedInDFA = NFAToDFACompiler.compile(forwardNFA, ConversionMode.CONTAINED_IN, options.debugOptions.printDFAs);
        DFA dfaReversed = NFAToDFACompiler.compile(reversedNFA, ConversionMode.BASIC, options.debugOptions.printDFAs);
        DFA dfaSearch = NFAToDFACompiler.compile(forwardNFA, ConversionMode.DFA_SEARCH, options.debugOptions.printDFAs);

        // A self-restarting reversed DFA: during a backwards scan from a suffix occurrence, a dead state means no
        // match can exist further down, so the scan can stop instead of continuing to the search's lower bound.
        DFA dfaReversedSearch = NFAToDFACompiler.compile(reversedNFA, ConversionMode.BASIC, options.debugOptions.printDFAs);

        if (options.debugOptions.printDFAs) {
            printDFARepresentations(dfa, containedInDFA, dfaReversed, dfaSearch);
        }
        checkForOverLongDFAs(List.of(dfa, containedInDFA, dfaReversed, dfaSearch, dfaReversedSearch));

        var forwardFindMethodSpec = new FindMethodSpec(dfa, FindMethodSpec.MATCHES, true, factorization, CharacterDistribution.DEFAULT);
        var containedInFindMethodSpec = new FindMethodSpec(containedInDFA, FindMethodSpec.CONTAINEDIN, true, factorization, CharacterDistribution.DEFAULT);
        var reversedFindMethodSpec = new FindMethodSpec(dfaReversed, FindMethodSpec.BACKWARDS, false, factorization, CharacterDistribution.DEFAULT);
        var dfaSearchFindMethodSpec = new FindMethodSpec(dfaSearch, FindMethodSpec.FORWARDS, true, factorization, CharacterDistribution.DEFAULT);
        FindMethodSpec suffixSearchFindMethodSpec = null;
        // If the suffix can only ever occur in a match as the final characters, we can do a fast match backwards from the suffix without searching forwards
        Optional<String> sharedSuffix = factorization.getSharedSuffix().filter(StringUtils::isNotEmpty);
        boolean suffixOnlyAtMatchEnd = sharedSuffix.isPresent()
                && !dfaReversedSearch.canHaveAsProperInfix(StringUtils.reverse(sharedSuffix.get()))
                && !dfa.after(sharedSuffix.get()).map(postSuffix -> postSuffix.isAccepting() && !postSuffix.isTerminal()).orElse(false);
        if (factorization.getMaxLength().isEmpty() && suffixOnlyAtMatchEnd) {
            suffixSearchFindMethodSpec = new FindMethodSpec(dfaReversedSearch, FindMethodSpec.SUFFIX_SEARCH, false, factorization, CharacterDistribution.DEFAULT);
        }
        FindMethodSpec relaxedSuffixFindMethodSpec = null;
        // A weaker condition is that from a suffix, scanning backwards will return the start of the match.
        if (suffixSearchFindMethodSpec == null && factorization.getMaxLength().isEmpty() && sharedSuffix.isPresent()
                && !dfa.backwardsMatchFromSuffixCanMissEarlierMatches()) {
            relaxedSuffixFindMethodSpec = new FindMethodSpec(dfaReversedSearch, FindMethodSpec.RELAXED_SUFFIX_SEARCH, false, factorization, CharacterDistribution.DEFAULT);
        }
        return new DFAs(forwardFindMethodSpec, reversedFindMethodSpec, containedInFindMethodSpec, dfaSearchFindMethodSpec, suffixSearchFindMethodSpec, relaxedSuffixFindMethodSpec, factorization, lengthFilter,
                groupCount, captureProgram, leftmostLongest);
    }

    private static void checkForOverLongDFAs(List<DFA> dfas) {
        for (var dfa : dfas) {
            // TODO: Why Short.MAX_VALUE / 2--not obvious why this wouldn't work with Short.MAX_VALUE or Short.MAX_VALUE - 1;
            if (dfa.statesCount() > Short.MAX_VALUE / 2) {
                throw new IllegalStateException("Can't compile DFAs with more than " + (Short.MAX_VALUE / 2) + " states");
            }
        }
    }

    private static void printDFARepresentations(DFA dfa, DFA containedInDFA, DFA dfaReversed, DFA dfaSearch) {
        System.out.println("----dfa----");
        System.out.println(GraphViz.toGraphviz(dfa));
        System.out.println("----selfTransitioningDFA----");
        System.out.println(GraphViz.toGraphviz(containedInDFA));
        System.out.println("----reversedDFA----");
        System.out.println(GraphViz.toGraphviz(dfaReversed));
        System.out.println("----dfaSearch----");
        System.out.println(GraphViz.toGraphviz(dfaSearch));
    }

    private static Class<? extends Pattern> createPatternClass(String name, Class<? extends Matcher> m) {
        ClassBuilder builder = new ClassBuilder("Pattern" + name, "", "java/lang/Object", new String[]{"com/justinblank/strings/Pattern"});
        builder.addEmptyConstructor();
        var method = new Method("matcher", List.of("Ljava/lang/String;"), "Lcom/justinblank/strings/Matcher;", null);
        builder.addMethod(method);
        method
                .addBlock()
                .construct(name)
                .operate(DUP)
                .readVar(1, "Ljava/lang/String;")
                .call("<init>", name, "(Ljava/lang/String;)V", true)
                .addReturn(ARETURN);

        ClassCompiler compiler = new ClassCompiler(builder);
        return (Class<? extends Pattern>) MyClassLoader.getInstance().loadClass("Pattern" + name, compiler.writeClassAsBytes());
    }


    static class DFAs {
        final FindMethodSpec forwardFindMethodSpec;
        final FindMethodSpec reversedFindMethodSpec;
        final FindMethodSpec containedInFindMethodSpec;
        final FindMethodSpec dfaSearchFindMethodSpec;
        // Non-null when the regex has a shared suffix but no maximum length
        final FindMethodSpec suffixSearchFindMethodSpec;
        // Non-null when the strict suffix-search conditions fail but the language is closed under left extension
        final FindMethodSpec relaxedSuffixFindMethodSpec;
        final Factorization factorization;
        final LengthFilter lengthFilter;
        final Map<Integer, Offset> forwardOffsets;
        final int groupCount;
        /** Encoded tagged program used when captures need simulation, else null. */
        final int[] captureProgram;
        final boolean leftmostLongest;

        DFAs(FindMethodSpec forwardFindMethodSpec, FindMethodSpec reversedFindMethodSpec, FindMethodSpec containedInFindMethodSpec,
             FindMethodSpec dfaSearchFindMethodSpec, FindMethodSpec suffixSearchFindMethodSpec,
             FindMethodSpec relaxedSuffixFindMethodSpec, Factorization factorization, LengthFilter lengthFilter,
             int groupCount, int[] captureProgram, boolean leftmostLongest) {
            this.forwardFindMethodSpec = forwardFindMethodSpec;
            this.reversedFindMethodSpec = reversedFindMethodSpec;
            this.containedInFindMethodSpec = containedInFindMethodSpec;
            this.dfaSearchFindMethodSpec = dfaSearchFindMethodSpec;
            this.suffixSearchFindMethodSpec = suffixSearchFindMethodSpec;
            this.relaxedSuffixFindMethodSpec = relaxedSuffixFindMethodSpec;
            this.factorization = factorization;
            this.lengthFilter = lengthFilter;
            this.forwardOffsets = forwardFindMethodSpec.dfa.calculateOffsets(factorization);
            this.groupCount = groupCount;
            this.captureProgram = captureProgram;
            this.leftmostLongest = leftmostLongest;
        }
    }

}

