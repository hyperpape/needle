package com.justinblank.strings;

import com.justinblank.classcompiler.*;
import com.justinblank.classcompiler.Operation;
import com.justinblank.classcompiler.lang.*;
import com.justinblank.classcompiler.lang.Void;
import com.justinblank.strings.RegexAST.LengthFilter;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.stream.Collectors;

import static com.justinblank.classcompiler.CompilerUtil.descriptor;
import static com.justinblank.classcompiler.lang.ArrayRead.arrayRead;
import static com.justinblank.classcompiler.lang.BinaryOperator.*;
import static com.justinblank.classcompiler.lang.CodeElement.*;
import static com.justinblank.classcompiler.lang.Literal.literal;
import static com.justinblank.classcompiler.lang.UnaryOperator.not;
import static com.justinblank.strings.DFAMethodComponents.*;
import static org.objectweb.asm.Opcodes.*;

class DFAClassBuilder extends ClassBuilder {

    protected static final String STATE_FIELD = "state";
    protected static final String CHAR_FIELD = "c";
    protected static final String LENGTH_FIELD = "length";
    protected static final String STRING_FIELD = "string";
    protected static final String INDEX_FIELD = "index";
    protected static final String BYTE_CLASS_FIELD = "byteClass";
    protected static final String NEXT_START_FIELD = "nextStart";
    protected static final String FORWARD_START_FIELD = "forwardStart";
    protected static final String START_FIELD = "start";
    protected static final String END_FIELD = "end";
    protected static final String MATCHED_FIELD = "matched";
    protected static final String BYTE_CLASSES_CONSTANT = "BYTE_CLASSES";
    protected static final String PREFIX_CONSTANT = "PREFIX";
    protected static final String SUFFIX_CONSTANT = "SUFFIX";
    protected static final String INFIX_CONSTANT = "INFIX";
    protected static final String FIRST_BYTE_MASK = "FIRST_BYTE_MASK";
    protected static final String TAIL_LOOP_MASK = "TAIL_LOOP_MASK";
    protected static final String LENGTH_FILTER = "LENGTH_FILTER";
    protected static final String INDEX_BACKWARDS = "indexBackwards";
    protected static final String CAPTURE_PROGRAM = "CAPTURE_PROGRAM";
    protected static final String DIRECT_CAPTURE_PLAN = "DIRECT_CAPTURE_PLAN";
    protected static final String DIRECT_CAPTURE_PLAN_LITERALS = "DIRECT_CAPTURE_PLAN_LITERALS";
    protected static final String SUFFIX_CAPTURE_PLAN = "SUFFIX_CAPTURE_PLAN";
    protected static final String CAPTURE_SUPPORT = "CAPTURE_SUPPORT";
    protected static final String BACKWARDS_DISTANCE = "BACKWARDS_DISTANCE";

    private final FindMethodSpec forwardFindMethodSpec;
    private final FindMethodSpec reversedFindMethodSpec;
    private final FindMethodSpec containedInFindMethodSpec;
    private final FindMethodSpec dfaSearchFindMethodSpec;
    private final FindMethodSpec suffixSearchFindMethodSpec;
    private final FindMethodSpec relaxedSuffixFindMethodSpec;
    private final Factorization factorization;
    private final LengthFilter lengthFilter;
    private final Map<Integer, Offset> forwardOffsets;
    private final int groupCount;
    private final int[] directCapturePlan;
    private final String directCapturePlanLiterals;
    private final int[] suffixCapturePlan;
    private final int[] captureProgram;
    private final boolean leftmostLongest;
    private boolean hasBackwardsDistanceConstant;

    private final DFAStateTransitions stateTransitions = new DFAStateTransitions();
    /** Per-spec byte-class partitions; null when the DFA cannot use byte classes. */
    private final Map<FindMethodSpec, ByteClasses> specByteClasses = new HashMap<>();
    /** Distinct byte-class partitions shared by the specs that can use them. */
    private final Map<ByteClasses, Integer> byteClassIds = new LinkedHashMap<>();
    private final CompilerOptions compilerOptions;

    /**
     * @param className the simple class name of the class to be created
     */
    DFAClassBuilder(String className, DFACompiler.DFAs dfas, CompilerOptions options) {
        super(className, "", "com/justinblank/strings/AbstractCapturingMatcher", new String[]{"com/justinblank/strings/CapturingMatcher"});
        this.forwardFindMethodSpec = dfas.forwardFindMethodSpec;
        this.containedInFindMethodSpec = dfas.containedInFindMethodSpec;
        this.reversedFindMethodSpec = dfas.reversedFindMethodSpec;
        this.dfaSearchFindMethodSpec = dfas.dfaSearchFindMethodSpec;
        this.suffixSearchFindMethodSpec = dfas.suffixSearchFindMethodSpec;
        this.relaxedSuffixFindMethodSpec = dfas.relaxedSuffixFindMethodSpec;
        this.factorization = dfas.factorization;
        this.lengthFilter = dfas.lengthFilter;
        this.compilerOptions = options;
        this.forwardOffsets = dfas.forwardOffsets;
        this.groupCount = dfas.groupCount;
        this.directCapturePlan = dfas.directCapturePlan;
        this.directCapturePlanLiterals = dfas.directCapturePlanLiterals;
        this.suffixCapturePlan = dfas.suffixCapturePlan;
        this.captureProgram = dfas.captureProgram;
        this.leftmostLongest = dfas.leftmostLongest;
        // Each DFA gets the byte classes its own transitions need. Specs whose DFAs admit identical partitions share a
        // single set (and a single BYTE_CLASSES array); otherwise they get their own.
        for (var spec : allSpecs()) {
            ByteClasses byteClasses = spec.dfa.byteClasses().orElse(null);
            specByteClasses.put(spec, byteClasses);
            if (byteClasses != null) {
                if (!byteClassIds.containsKey(byteClasses)) {
                    byteClassIds.put(byteClasses, byteClassIds.size());
                }
                spec.compilationPolicy.useByteClassesForAllStates = true;
            }
        }
    }

    private ByteClasses byteClasses(FindMethodSpec spec) {
        return specByteClasses.get(spec);
    }

    private String byteClassesConstant(FindMethodSpec spec) {
        int id = byteClassIds.get(byteClasses(spec));
        return id == 0 ? BYTE_CLASSES_CONSTANT : BYTE_CLASSES_CONSTANT + "_" + id;
    }

    boolean useShorts(FindMethodSpec spec) {
        return spec.dfa.statesCount() > Byte.MAX_VALUE;
    }

    String getStateArrayType(FindMethodSpec spec) {
        return useShorts(spec) ? "S" : "B";
    }

    List<FindMethodSpec> allSpecs() {
        if (suffixSearchFindMethodSpec != null) {
            // The suffix-driven search replaces the forwards and backwards index methods, so the specs backing them
            // are omitted and no methods or constants are emitted for their DFAs
            return List.of(forwardFindMethodSpec, containedInFindMethodSpec, suffixSearchFindMethodSpec);
        }
        if (relaxedSuffixFindMethodSpec != null) {
            // The relaxed suffix-driven search still uses the forwards index method to find match ends; the
            // backwards index method is unused
            return List.of(forwardFindMethodSpec, containedInFindMethodSpec, dfaSearchFindMethodSpec, relaxedSuffixFindMethodSpec);
        }
        return List.of(forwardFindMethodSpec, reversedFindMethodSpec, containedInFindMethodSpec, dfaSearchFindMethodSpec);
    }

    void initMethods() {
        addStateTransitionStrings();
        addStateMethods();
        if (shouldInitByteClasses()) {
            addByteClasses();
            if (shouldPopulateByteClassArrays()) {
                populateByteClassArrays();
            }
            // these methods depend on being called after addStateMethodTransitionStrings()
            setByteClassTransitions(forwardFindMethodSpec);
            setByteClassTransitions(containedInFindMethodSpec);
            if (suffixSearchFindMethodSpec != null) {
                setByteClassTransitions(suffixSearchFindMethodSpec);
            } else if (relaxedSuffixFindMethodSpec != null) {
                setByteClassTransitions(dfaSearchFindMethodSpec);
                setByteClassTransitions(relaxedSuffixFindMethodSpec);
            } else {
                setByteClassTransitions(reversedFindMethodSpec);
                setByteClassTransitions(dfaSearchFindMethodSpec);
            }
        }

        addAffixConstants();
        addBackwardsDistanceConstant();
        addCaptureSupport();
        // TODO: refactor to use compilation policy
        if (suffixSearchFindMethodSpec == null) {
            // FIRST_BYTE_MASK is only consumed by the forwards index method, which the suffix-driven search
            // replaces
            dfaSearchFindMethodSpec.dfa.initialAsciiBytes().ifPresent(byteMask -> {
                if (shouldIncludeFirstByteMask()) {
                    addArrayConstant(FIRST_BYTE_MASK, ACC_PRIVATE, byteMask);
                }
            });
        }
        // TAIL_LOOP_MASK is used by the matches method and the forwards index method for fast-scanning
        // past characters accepted by a terminal self-loop (e.g. ".*"). Only emit the array constant when
        // the bail-out condition actually requires the mask (more than 2 ASCII rejections or partial non-ASCII
        // coverage); for simple cases (0-2 rejections with all non-ASCII accepted) we generate direct comparisons.
        dfaSearchFindMethodSpec.dfa.tailLoop().ifPresent(tailLoopState -> {
            var tailState = dfaSearchFindMethodSpec.dfa.allStates().get(tailLoopState);
            tailState.tailLoopCharMask().ifPresent(mask -> {
                if (tailLoopNeedsMask(mask)) {
                    addArrayConstant(TAIL_LOOP_MASK, ACC_PRIVATE, mask);
                }
            });
        });

        createMatchesMethod(forwardFindMethodSpec);
        createContainedInMethod(containedInFindMethodSpec);
        createFindMethod();
        createFindMethodInternal();
        if (suffixSearchFindMethodSpec != null) {
            createSuffixDrivenIndexMethod(suffixSearchFindMethodSpec);
        } else if (relaxedSuffixFindMethodSpec != null) {
            createIndexMethod(dfaSearchFindMethodSpec);
            createRelaxedSuffixDrivenIndexMethod(relaxedSuffixFindMethodSpec);
        } else {
            createIndexMethod(dfaSearchFindMethodSpec);
            if (!factorization.canOnlyHaveOneLength()) {
                createIndexMethodReversed(reversedFindMethodSpec, forwardFindMethodSpec.dfa);
            }
        }
        for (var spec : allSpecs()) {
            if (spec == reversedFindMethodSpec && spec.dfa.acceptingStates().isEmpty()) {
                continue;
            }
            addWasAcceptedMethod(spec);
        }
        addStartAndEndMethods();
        addConstructor();
        addFields();
    }


    private void addAffixConstants() {
        // Although we have a separate compilationPolicy for each spec, they share prefix/suffix/infix
        if (allSpecs().stream().anyMatch(s -> s.compilationPolicy.usePrefix)) {
            allSpecs().get(0).compilationPolicy.getPrefix().ifPresent(prefix -> {
                addConstant(PREFIX_CONSTANT, CompilerUtil.STRING_DESCRIPTOR, prefix);
            });
        }
        if (allSpecs().stream().anyMatch(s -> s.compilationPolicy.useSuffix) || suffixSearchFindMethodSpec != null
                || relaxedSuffixFindMethodSpec != null) {
            allSpecs().get(0).compilationPolicy.getSuffix().ifPresent(suffix -> {
                addConstant(SUFFIX_CONSTANT, CompilerUtil.STRING_DESCRIPTOR, suffix);
            });
        }
        if (allSpecs().stream().anyMatch(s -> s.compilationPolicy.useInfixes)) {
            allSpecs().get(0).compilationPolicy.getInfix().ifPresent(infix -> {
                addConstant(INFIX_CONSTANT, CompilerUtil.STRING_DESCRIPTOR, infix);
            });
        }
    }

    private void addBackwardsDistanceConstant() {
        if (suffixSearchFindMethodSpec != null || relaxedSuffixFindMethodSpec != null
                || factorization.canOnlyHaveOneLength()) {
            return;
        }
        int[] distances = reversedFindMethodSpec.dfa.distancesToAccepting();
        boolean hasDeterminedDistance = false;
        for (int distance : distances) {
            if (distance > 0) {
                hasDeterminedDistance = true;
                break;
            }
        }
        if (!hasDeterminedDistance) {
            return;
        }
        hasBackwardsDistanceConstant = true;
        addArrayConstant(BACKWARDS_DISTANCE, ACC_PRIVATE | ACC_STATIC | ACC_FINAL, distances);
    }

    private void addCaptureSupport() {
        if (captureProgram != null) {
            addArrayConstant(CAPTURE_PROGRAM, ACC_PRIVATE | ACC_STATIC | ACC_FINAL, captureProgram);
        }
        else if (directCapturePlan != null) {
            addArrayConstant(DIRECT_CAPTURE_PLAN, ACC_PRIVATE | ACC_STATIC | ACC_FINAL, directCapturePlan);
            if (directCapturePlanLiterals != null) {
                addConstant(DIRECT_CAPTURE_PLAN_LITERALS, CompilerUtil.STRING_DESCRIPTOR, directCapturePlanLiterals);
            }
        }
        else if (suffixCapturePlan != null) {
            addArrayConstant(SUFFIX_CAPTURE_PLAN, ACC_PRIVATE | ACC_STATIC | ACC_FINAL, suffixCapturePlan);
        }
        addField(new Field(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, CAPTURE_SUPPORT,
                "Lcom/justinblank/strings/CaptureSupport;", null, null));
        Block block = addStaticBlock();
        if (groupCount == 0) {
            // A pattern with no groups shares the canonical empty support instead of allocating one.
            block.callStatic("empty", "com/justinblank/strings/CaptureSupport",
                    "()Lcom/justinblank/strings/CaptureSupport;");
        }
        else {
            block.push(groupCount);
            if (captureProgram != null) {
                block.readStatic(CAPTURE_PROGRAM, "[I");
            }
            else {
                block.operate(ACONST_NULL);
            }
            if (directCapturePlan != null) {
                block.readStatic(DIRECT_CAPTURE_PLAN, "[I");
            }
            else {
                block.operate(ACONST_NULL);
            }
            if (directCapturePlanLiterals != null) {
                block.readStatic(DIRECT_CAPTURE_PLAN_LITERALS, CompilerUtil.STRING_DESCRIPTOR);
            }
            else {
                block.operate(ACONST_NULL);
            }
            if (suffixCapturePlan != null) {
                block.readStatic(SUFFIX_CAPTURE_PLAN, "[I");
            }
            else {
                block.operate(ACONST_NULL);
            }
            block.push(leftmostLongest);
            block.callStatic("create", "com/justinblank/strings/CaptureSupport",
                    "(I[I[ILjava/lang/String;[IZ)Lcom/justinblank/strings/CaptureSupport;");
        }
        block.putStatic(CAPTURE_SUPPORT, true, "Lcom/justinblank/strings/CaptureSupport;");
    }

    private boolean shouldIncludeFirstByteMask() {
        return dfaSearchFindMethodSpec.canSeekForInitialByte();
    }

    private boolean shouldPopulateByteClassArrays() {
        for (var spec : allSpecs()) {
            if (spec.compilationPolicy.useByteClassesForAllStates) {
                return true;
            }
        }
        return false;
    }

    private boolean shouldInitByteClasses() {
        for (var spec : allSpecs()) {
            if (spec.compilationPolicy.requiresByteClasses()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Creates string constants representing the state transitions, then adds a static block that processes those
     * string constants to populate the state transition arrays in the DFA class.
     *
     * @param spec
     */
    private void setByteClassTransitions(FindMethodSpec spec) {
        if (byteClasses(spec) == null) {
            return;
        }
        List<String> constantNames = addStateTransitionStringConstants(spec);
        addCallsToFillStateTransitionArrays(spec, constantNames);
    }

    private List<String> addStateTransitionStringConstants(FindMethodSpec spec) {
        List<String> names = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (var entry : stateTransitions.byteClassStringMaps.get(spec.statesConstant())) {
            if (sb.length() + 1 + entry.length() >= 65536) {
                names.add(addConstantForByteClassString(spec, names, sb));
                sb = new StringBuilder();
                first = true;
            }
            if (!first) {
                sb.append(ByteClassUtil.STATE_DELINEATOR);
            }
            first = false;
            sb.append(entry);
        }
        if (sb.length() != 0) {
            names.add(addConstantForByteClassString(spec, names, sb));
        }
        return names;
    }

    private void addCallsToFillStateTransitionArrays(FindMethodSpec spec, List<String> names) {
        Block block = addStaticBlock();
        for (var name : names) {
            String field = spec.statesConstant();
            block.readStatic(field, "[" + getStateArrayType(spec));
            // 2 in order to accomodate forced catchAll?
            // TODO: could we shrink these if arrays if we redid our byteClasses to be 0 indexed?
            block.push(getEffectiveByteClassCount(byteClasses(spec).byteClassCount));

            block.readStatic(name, CompilerUtil.STRING_DESCRIPTOR);

            if (useShorts(spec)) {
                block.callStatic("fillMultipleByteClassesFromStringUsingShorts_singleArray", CompilerUtil.internalName(ByteClassUtil.class), "([SILjava/lang/String;)V");
                if (compilerOptions.debugOptions.trackStates) {
                    block.readStatic(spec.name.toUpperCase(), CompilerUtil.internalName(FindMethodSpec.class), CompilerUtil.descriptor(String.class));
                    block.readStatic(spec.statesConstant(), "[" + getStateArrayType(spec));
                    block.callStatic("debugStateArrays", CompilerUtil.internalName(DFADebugUtils.class), "(Ljava/lang/String;[S)V");
                }
            } else {
                block.callStatic("fillMultipleByteClassesFromString_singleArray", CompilerUtil.internalName(ByteClassUtil.class), "([BILjava/lang/String;)V");
                if (compilerOptions.debugOptions.trackStates) {
                    block.readStatic(spec.name.toUpperCase(), CompilerUtil.internalName(FindMethodSpec.class), CompilerUtil.descriptor(String.class));
                    block.readStatic(spec.statesConstant(), "[" + getStateArrayType(spec));
                    block.callStatic("debugStateArrays", CompilerUtil.internalName(DFADebugUtils.class), "(Ljava/lang/String;[B)V");
                }
            }
        }
    }

    private int getEffectiveByteClassCount(int byteClassCount) {
        if (byteClassCount > CompilationPolicy.THRESHOLD_TO_ROUND_UP_ALL_BYTECLASSES) {
            return byteClassCount;
        } else if (byteClassCount < 3) {
            return byteClassCount;
        } else if (byteClassCount < 4) {
            return 4;
        } else if (byteClassCount < 8) {
            return 8;
        } else if (byteClassCount < 16) {
            return 16;
        }
        return byteClassCount;
    }

    private String addConstantForByteClassString(FindMethodSpec spec, List<String> names, StringBuilder sb) {
        String name = "BYTE_CLASS_STRING_" + spec.statesConstant() + names.size();
        addField(new Field(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                name,
                CompilerUtil.descriptor(String.class),
                null,
                sb.toString()));
        return name;
    }

    /**
     * Create a static block populating the array of byteClasses that maps a character <= 128 to a byteClass. By mapping
     * characters to byteClasses, we can make our state transition arrays smaller.
     */
    private void addByteClasses() {
        for (var entry : byteClassIds.entrySet()) {
            ByteClasses byteClasses = entry.getKey();
            int id = entry.getValue();
            String constant = id == 0 ? BYTE_CLASSES_CONSTANT : BYTE_CLASSES_CONSTANT + "_" + id;
            addField(new Field(ACC_STATIC | ACC_PRIVATE | ACC_FINAL, constant, "[B", null, null));
            var staticBlock = addStaticBlock();

            // All characters that cannot be recognized by the DFA are represented with 0
            Block block = staticBlock.push(DFA.MAX_CHAR_FOR_BYTECLASSES + 2)
                    .newArray(T_BYTE)
                    .putStatic(constant, true, "[B");
            block.readStatic(constant, "[B")
                    .push(0)
                    .callStatic("fill", "java/util/Arrays", "([BB)V");
            int start = 0;
            int end = 0;
            int byteClass = byteClasses.ranges[start];

            // Identify runs of characters that are mapped to the same byte class. For each of these runs, we emit a call to
            // ByteClassUtil#fillBytes() to fill the array with the number representing that byte class.
            while (end < DFA.MAX_CHAR_FOR_BYTECLASSES + 2) {
                if (byteClasses.ranges[end] != byteClass) {
                    if (byteClass != 0) {
                        staticBlock.readStatic(constant, "[B")
                                .push(byteClass)
                                .push(start)
                                .push(end - 1)
                                .callStatic("fillBytes", "com/justinblank/strings/ByteClassUtil", "([BBII)V");
                    }
                    start = end;
                    byteClass = byteClasses.ranges[end];
                }
                end++;
            }
            staticBlock.readStatic(constant, "[B")
                    .push(byteClasses.catchAll)
                    .push(DFA.MAX_CHAR_FOR_BYTECLASSES + 1)
                    .push(DFA.MAX_CHAR_FOR_BYTECLASSES + 1)
                    .callStatic("fillBytes", CompilerUtil.internalName(ByteClassUtil.class), "([BBII)V");
        }
    }

    /**
     * Create array of arrays of state transitions. Those arrays are of the form int[][]. This method does not populate
     * the underlying int[] values, it just adds them to the top level array.
     */
    private void populateByteClassArrays() {
        for (var spec : allSpecs()) {
            if (byteClasses(spec) != null) {
                populateByteClassArrays(spec);
            }
        }
    }

    private void populateByteClassArrays(FindMethodSpec spec) {
        String descriptor = "[" + getStateArrayType(spec);
        addField(new Field(ACC_STATIC | ACC_PRIVATE | ACC_FINAL, spec.statesConstant(), descriptor, null, null));
        var staticBlock = addStaticBlock();

        int stateTransitionArraySize = spec.statesCount() * getEffectiveByteClassCount(byteClasses(spec).byteClassCount);
        if (stateTransitionArraySize <= 0) {
            throw new PatternClassCompilationException("State transition array size must be positive");
        }
        staticBlock.push(stateTransitionArraySize)
                // TODO: bit of a hack--should have a proper way of generating T_SHORT/T_BYTE
                .newArray(getStateArrayType(spec).equals("S") ? T_SHORT : T_BYTE)
                .putStatic(spec.statesConstant(), true, descriptor);
        staticBlock.readStatic(spec.statesConstant(), "[" + getStateArrayType(spec));
        staticBlock.push(-1);
        staticBlock.callStatic("fill", CompilerUtil.internalName(Arrays.class), "([" + getStateArrayType(spec) + getStateArrayType(spec) + ")V");
    }

    private Method createIndexMethod(FindMethodSpec spec) {
        var vars = new MatchingVars(4, 1, 3, 2, 5);
        int varIndex = 6;
        vars.setWasAcceptedVar(varIndex++);
        vars.setLastMatchVar(varIndex++);
        vars.setByteClassVar(varIndex++);
        if (spec.compilationPolicy.useSuffix || spec.compilationPolicy.useInfixes) {
            vars.setSuffixIndexVar(varIndex++);
        }
        if (spec.compilationPolicy.useMaxStart) {
            vars.setMaxStartVar(varIndex++);
        }
        var method = mkMethod(spec.indexMethod(), List.of("I", "I"), "I", vars);

        DFAMethodComponents.setLengthLocalVariable(method);
        if (spec.compilationPolicy.useMaxStart) {
            method.set(MatchingVars.MAX_START, sub(read(MatchingVars.LENGTH), factorization.getMinLength()));
        }

        method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));
        method.set(MatchingVars.STATE, 0);
        // A search starting past the end of the haystack can never match; without
        // this guard, an empty-capable pattern would report a bogus match at the
        // initial index forever.
        // Note the INDEX local is initialized to the FROM parameter.
        method.cond(gt(read(MatchingVars.INDEX), read(MatchingVars.LENGTH)))
                .withBody(returnValue(-1));
        if (spec.dfa.isAccepting()) {
            // A pattern matching the empty string matches at FROM itself; record
            // that before scanning so an empty match at the start is never skipped.
            method.set(MatchingVars.LAST_MATCH, read(MatchingVars.INDEX));
        } else {
            method.set(MatchingVars.LAST_MATCH, -1);
        }
        // Default the lower bound to FROM. The prefix and suffix/infix searches always raise it. So do the
        // first-byte/predicate searches, but only when state 0 has no self-transitions: the predicate and
        // initial-byte sets skip self-transitions, so a self-transition can skip a character that is itself a valid
        // match start (e.g. the leading a* of "a*bc"), which makes the seed an upper bound instead of a lower bound.
        method.fieldSet(get(FORWARD_START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX));

        List<CodeElement> outerLoopBody = new ArrayList<>();

        if (spec.compilationPolicy.useMaxStart) {
            method.loop(DFAMethodComponents.inBoundsForStart(), outerLoopBody);
        } else {
            method.loop(DFAMethodComponents.inBounds(), outerLoopBody);
        }
        if (spec.compilationPolicy.usePrefix) {
            var prefix = spec.compilationPolicy.getPrefix().orElseThrow();
            var postPrefixState = spec.dfa.after(prefix).orElseThrow(()
                    -> new IllegalStateException("No DFA state available after consuming prefix. This should be impossible"));
            int state = postPrefixState.getStateNumber();

            outerLoopBody.add(set(MatchingVars.INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                    getStatic(PREFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)),
                    read(MatchingVars.INDEX))));
            outerLoopBody.add(cond(eq(-1, read(MatchingVars.INDEX))).withBody(
                    returnValue(-1)));
            outerLoopBody.add(setForwardStart());
            if (spec.compilationPolicy.useSuffix) {
                outerLoopBody.add(set(MatchingVars.SUFFIX_INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                        getStatic(SUFFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)), read(MatchingVars.INDEX))));
                outerLoopBody.add(cond(eq(-1, read(MatchingVars.SUFFIX_INDEX))).withBody(returnValue(-1)));
                outerLoopBody.add(cond(gt(sub(read(MatchingVars.SUFFIX_INDEX), factorization.getMaxLength().orElseThrow()), read(MatchingVars.INDEX))).withBody(List.of(
                        updateIndexBasedOnSuffixIndex(), skip())));
            }
            outerLoopBody.add(set(MatchingVars.INDEX, plus(prefix.length(), read(MatchingVars.INDEX))));
            outerLoopBody.add(set(MatchingVars.STATE, state));
            if (postPrefixState.isAccepting()) {
                outerLoopBody.add(set(MatchingVars.LAST_MATCH, read(MatchingVars.INDEX)));
            }
        } else if (spec.compilationPolicy.useSuffix) {
            outerLoopBody.add(set(MatchingVars.SUFFIX_INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                    getStatic(SUFFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)), read(MatchingVars.INDEX))));
            outerLoopBody.add(cond(eq(-1, read(MatchingVars.SUFFIX_INDEX))).withBody(returnValue(-1)));
            outerLoopBody.add(updateIndexBasedOnSuffixIndex());
            outerLoopBody.add(setForwardStart());
            outerLoopBody.add(set(MatchingVars.STATE, 0));
        } else if (spec.compilationPolicy.useInfixes) {
            outerLoopBody.add(set(MatchingVars.SUFFIX_INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                    getStatic(INFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)), read(MatchingVars.INDEX))));
            outerLoopBody.add(cond(eq(-1, read(MatchingVars.SUFFIX_INDEX))).withBody(returnValue(-1)));
            outerLoopBody.add(updateIndexBasedOnSuffixIndex());
            outerLoopBody.add(setForwardStart());
            outerLoopBody.add(set(MatchingVars.STATE, 0));
        } else if (spec.canSeekForPredicate()) {
            boolean canAdvanceFromAcceptingState = spec.dfa.canAdvanceFromAcceptingState();
            var outerSeek = and(DFAMethodComponents.inBounds(), lte(read(MatchingVars.STATE), 0));
            if (canAdvanceFromAcceptingState) {
                outerSeek = and(hasNoLastMatch(spec), outerSeek);
            }
            outerLoopBody.add(set(MatchingVars.STATE, 0));
            List<CodeElement> predicateMatchBody = new ArrayList<>();
            if (!spec.dfa.hasSelfTransition()) {
                predicateMatchBody.add(setForwardStart());
            }
            predicateMatchBody.add(set(MatchingVars.STATE, spec.dfa.forwardFollowingState().getStateNumber()));
            predicateMatchBody.add(DFAMethodComponents.incrementIndex());
            predicateMatchBody.add(spec.dfa.forwardFollowingState().isAccepting()
                    ? set(MatchingVars.LAST_MATCH, read(MatchingVars.INDEX)) : new NoOpStatement());
            outerLoopBody.add(loop(outerSeek,
                    List.of(
                            set(MatchingVars.CHAR, DFAMethodComponents.readChar()),
                            cond(generatePredicate(spec.dfa))
                                    .withBody(predicateMatchBody)
                                    .orElse(List.of(
                                            DFAMethodComponents.incrementIndex(),
                                            set(MatchingVars.STATE, -1)))
                    )));
        } else if (spec.canSeekForInitialByte()) {
            outerLoopBody.add(set(MatchingVars.STATE, 0));
            List<CodeElement> initialByteMatchBody = spec.dfa.hasSelfTransition()
                    ? List.<CodeElement>of(escape())
                    : List.<CodeElement>of(setForwardStart(), escape());
            outerLoopBody.add(loop(and(DFAMethodComponents.hasNoLastMatch(spec),
                            and(DFAMethodComponents.inBounds(),
                                    lte(read(MatchingVars.STATE), 0)))
                    , List.of(set(MatchingVars.CHAR, DFAMethodComponents.readChar()),
                            cond(matchDFAInitialByte()).withBody(initialByteMatchBody).orElse(List.of(DFAMethodComponents.incrementIndex())))));
        } else {
            outerLoopBody.add(set(MatchingVars.STATE, 0));
            outerLoopBody.add(setForwardStart());
        }

        // We only need to call wasAccepted at the top of our loop if matching a prefix/initial state can leave us in
        // an accepting state. Otherwise, we can skip that check.
        var innerLoopMustCallWasAccepted = isInnerLoopMustCallWasAccepted(spec);
        var innerLoopBoundary = DFAMethodComponents.inBounds();
        if (spec.compilationPolicy.usePrefix || (!(spec.compilationPolicy.useSuffix || spec.compilationPolicy.useInfixes) && spec.canSeekForPredicate())) {
            innerLoopBoundary = and(neq(0, read(MatchingVars.STATE)), innerLoopBoundary);
        }
        var tailLoop = spec.dfa.tailLoop();
        var tailLoopState = tailLoop.map(integer -> spec.dfa.allStates().get(integer));
        var tailLoopMask = tailLoopState.flatMap(DFA::tailLoopCharMask);
        // Only exit the inner loop on the tail-loop state when we have a mask for fast-scanning.
        // Without the mask we must continue through the normal state-machine processing.
        if (tailLoopMask.isPresent()) {
            innerLoopBoundary = and(neq(tailLoop.get(), read(MatchingVars.STATE)), innerLoopBoundary);
        }
        Loop innerLoop = loop(innerLoopBoundary,
                List.of(
                        innerLoopMustCallWasAccepted ? DFAMethodComponents.setLastMatchIfAccepted(spec) : new NoOpStatement(),

                        set(MatchingVars.CHAR, DFAMethodComponents.readChar()),
                        DFAMethodComponents.incrementIndex(),
                        // This check is necessary so that we don't get an array index out of bounds looking up a byteclass
                        // using non-ascii character from the haystack as our index
                        // TODO: performing this check should be ok regardless of whether we're using byteclasses--
                        //  maybe even a valuable speedup?
                        // TODO: consider an entirely separate version if we're using byteclasses
                        // current implementation seems overcomplicated

                        maxCharacterCheckIsRequired(spec) ? cond(gt(read(MatchingVars.CHAR), literal((int) spec.dfa.maxChar()))).withBody(List.of(
                                set(MatchingVars.STATE, -1),
                                cond(DFAMethodComponents.hasLastMatch(spec)).withBody(
                                        returnValue(read(MatchingVars.LAST_MATCH))
                                ),
                                skip()
                        )) : new NoOpStatement(),

                        spec.compilationPolicy.useByteClassesForAllStates ? setByteClass(spec) : new NoOpStatement(),
                        spec.compilationPolicy.useByteClassesForAllStates ? buildStateLookupFromByteClass(spec) : buildStateSwitch(spec, -1),
                        DFAMethodComponents.returnLastMatchIfDeadState(),
                        spec.canSeekForInitialByte() ? cond(eq(0, read(MatchingVars.STATE))).withBody(escape()) : new NoOpStatement(),
                        (!spec.compilationPolicy.usePrefix && (spec.compilationPolicy.useSuffix || spec.compilationPolicy.useInfixes)) ? cond(and(gt(read(MatchingVars.INDEX), read(MatchingVars.SUFFIX_INDEX)), eq(0, read(MatchingVars.STATE)))).withBody(escape()) : new NoOpStatement(),
                        DFAMethodComponents.setLastMatchIfAccepted(spec)
                ));
        outerLoopBody.add(innerLoop);

        tailLoopMask.ifPresent(mask -> {
            int tailState = tailLoop.get();
            Optional<Expression> bailOut = buildBailOutCondition(mask);
            if (bailOut.isEmpty()) {
                // Accepts every character (e.g. dotall .*): match goes to end of string
                outerLoopBody.add(
                        cond(eq(read(MatchingVars.STATE), literal(tailState)))
                                .withBody(List.of(
                                        set(MatchingVars.LAST_MATCH, read(MatchingVars.LENGTH)))));
            } else {
                List<CodeElement> fastScanBody = new ArrayList<>();
                fastScanBody.add(set(MatchingVars.CHAR, DFAMethodComponents.readChar()));
                fastScanBody.add(DFAMethodComponents.incrementIndex());
                fastScanBody.add(cond(bailOut.get()).withBody(returnValue(read(MatchingVars.LAST_MATCH))));
                fastScanBody.add(set(MatchingVars.LAST_MATCH, read(MatchingVars.INDEX)));
                outerLoopBody.add(
                        cond(eq(read(MatchingVars.STATE), literal(tailState)))
                                .withBody(List.of(
                                        loop(DFAMethodComponents.inBounds(), fastScanBody))));
            }
        });

        method.returnValue(read(MatchingVars.LAST_MATCH));

        return method;
    }

    private static boolean maxCharacterCheckIsRequired(FindMethodSpec spec) {
        return spec.dfa.maxChar() < Character.MAX_VALUE && spec.compilationPolicy.useByteClassesForAllStates;
    }

    private boolean isInnerLoopMustCallWasAccepted(FindMethodSpec spec) {
        if (spec.dfa.isAccepting()) {
            return true;
        } else {
            return spec.compilationPolicy.getPrefix().flatMap(spec.dfa::after).map(DFA::isAccepting).orElse(false);
        }
    }

    private Expression generatePredicate(DFA dfa) {
        var forwardTransitions = dfa.getTransitionsLeavingZeroState();
        if (forwardTransitions.isEmpty() || forwardTransitions.size() > 2) {
            throw new IllegalStateException("Cannot create predicate for " + forwardTransitions.size() + " ranges");
        }
        if (forwardTransitions.size() == 1) {
            var range = forwardTransitions.get(0).getLeft();
            if (range.isSingleCharRange()) {
                return eq(read(MatchingVars.CHAR), (int) range.getStart());
            } else {
                return and(
                        gte(read(MatchingVars.CHAR), (int) range.getStart()),
                        lte(read(MatchingVars.CHAR), (int) range.getEnd()));
            }
        } else {
            var char2 = forwardTransitions.get(1).getLeft().getEnd();
            var char1 = forwardTransitions.get(0).getLeft().getStart();
            return or(
                    eq(read(MatchingVars.CHAR), (int) char1),
                    eq(read(MatchingVars.CHAR), (int) char2));
        }
    }

    private Expression matchDFAInitialByte() {
        return arrayRead(getStatic(FIRST_BYTE_MASK, ReferenceType.of(getClassName()), ArrayType.of(Builtin.BOOL)),
                min(cast(Builtin.I, read(MatchingVars.CHAR)), literal(128)));
    }

    /**
     * Record the position at which the forwards search began scanning the current match candidate. The DFA can shift
     * the match start forwards through an overlapping occurrence (e.g. "aaa[cd]" on "aaaac"), so this is only a
     * lower bound on the start, used to bound the backwards start scan.
     */
    private CodeElement setForwardStart() {
        return fieldSet(get(FORWARD_START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX));
    }

    /**
     * Check whether a character is accepted by the tail-loop self-loop. Uses a boolean[129] mask where
     * entries 0-127 correspond to ASCII characters and entry 128 is the catch-all for non-ASCII.
     */
    private Expression tailLoopCharCheck(Expression charExpr) {
        return arrayRead(getStatic(TAIL_LOOP_MASK, ReferenceType.of(getClassName()), ArrayType.of(Builtin.BOOL)),
                min(cast(Builtin.I, charExpr), literal(128)));
    }

    /**
     * Returns true when the tail-loop rejection set is large enough that the mask array must be emitted
     * (more than 2 ASCII rejections, or non-ASCII not all accepted). Returns false when simple comparisons
     * suffice and the mask constant can be omitted.
     */
    private static boolean tailLoopNeedsMask(boolean[] mask) {
        int rejectedCount = 0;
        for (int i = 0; i < 128 && rejectedCount <= 2; i++) {
            if (!mask[i]) {
                rejectedCount++;
            }
        }
        return rejectedCount > 2 || !mask[128];
    }

    /**
     * Build the condition that causes the tail-loop fast scan to bail out. Prefers direct character
     * comparisons when only 1 or 2 ASCII characters are rejected (and all non-ASCII are accepted),
     * falling back to the general mask lookup otherwise. Returns empty when no character can ever
     * cause a bail-out (the self-loop accepts every character).
     */
    private Optional<Expression> buildBailOutCondition(boolean[] mask) {
        int rejectedCount = 0;
        int r1 = -1, r2 = -1;
        for (int i = 0; i < 128; i++) {
            if (!mask[i]) {
                rejectedCount++;
                if (rejectedCount == 1) r1 = i;
                else if (rejectedCount == 2) r2 = i;
                else break;
            }
        }

        if (rejectedCount == 0 && mask[128]) {
            // Accepts everything (e.g. dotall mode): never bail out
            return Optional.empty();
        } else if (rejectedCount == 1 && mask[128]) {
            return Optional.of(eq(read(MatchingVars.CHAR), literal(r1)));
        } else if (rejectedCount == 2 && mask[128]) {
            return Optional.of(or(eq(read(MatchingVars.CHAR), literal(r1)), eq(read(MatchingVars.CHAR), literal(r2))));
        } else {
            return Optional.of(not(tailLoopCharCheck(read(MatchingVars.CHAR))));
        }
    }

    /**
     * Build the loop body for the matches method's tail-loop fast scan. Reads each character,
     * checks for rejection (via simple comparison when possible, mask lookup otherwise),
     * and returns false on the first rejected character.
     */
    private CodeElement buildMatchesTailFastScan(boolean[] mask) {
        List<CodeElement> loopBody = new ArrayList<>();
        loopBody.add(set(MatchingVars.CHAR, DFAMethodComponents.readChar()));
        buildBailOutCondition(mask).ifPresent(bailOut ->
                loopBody.add(cond(bailOut).withBody(returnValue(literal(false)))));
        loopBody.add(DFAMethodComponents.incrementIndex());
        return loop(lt(read(MatchingVars.INDEX), read(MatchingVars.LENGTH)), loopBody);
    }

    /**
     * Build the tail-loop fast-scan condition for the matches method.
     * When the self-loop accepts every character (e.g. dotall), no scan is needed.
     */
    private CodeElement buildMatchesTailFastScanWithBailOut(boolean[] mask, int tailLoopState) {
        Optional<Expression> bailOut = buildBailOutCondition(mask);
        List<CodeElement> body = new ArrayList<>();
        if (bailOut.isPresent()) {
            body.add(buildMatchesTailFastScan(mask));
        }
        // else: accepts everything (e.g. dotall .*): no scan needed, just return true below
        body.add(returnValue(literal(true)));
        return cond(eq(read(MatchingVars.STATE), literal(tailLoopState))).withBody(body);
    }

    private CodeElement buildStateLookupFromByteClass(FindMethodSpec spec) {
        Type type = useShorts(spec) ? Builtin.S : Builtin.OCTET;
        var index = plus(read(BYTE_CLASS_FIELD), mul(read(MatchingVars.STATE), getEffectiveByteClassCount(byteClasses(spec).byteClassCount)));
        // TODO: use a cast here is a bit of a hack--we'll have to figure out the type inference story in mako
        return set(MatchingVars.STATE,
                cast(Builtin.I,
                        arrayRead(getStatic(spec.statesConstant(), ReferenceType.of(getFQCN()), ArrayType.of(type)), index)));
    }

    private CodeElement setByteClass(FindMethodSpec spec) {
        var byteClassRef = getStatic(byteClassesConstant(spec), ReferenceType.of(getFQCN()), ArrayType.of(Builtin.OCTET));
        var byteClassLookup = arrayRead(byteClassRef, read(MatchingVars.CHAR));

        return set(DFAClassBuilder.BYTE_CLASS_FIELD, byteClassLookup);
    }

    private static final int MAX_LAST_INDEX_SEEK_CHARS = 8;

    private static final class BackwardsSeek {
        boolean edgeSeek;
        int sourceState;
        char seekChar;
        final List<CharRange> selfLoopRanges = new ArrayList<>();
        List<Character> exitChars;

        boolean usesLastIndexOf() {
            return edgeSeek || (exitChars != null && !exitChars.isEmpty());
        }
    }

    private static BackwardsSeek backwardsSeek(FindMethodSpec spec) {
        DFA dfa = spec.dfa;
        int[] distances = dfa.distancesToAccepting();
        if (dfa.isAccepting() || distances[0] >= 0) {
            return null;
        }
        var edgeSeek = findDominatingEdgeSeek(dfa, distances);
        if (edgeSeek != null) {
            return edgeSeek;
        }
        var seek = new BackwardsSeek();
        var exitRanges = new ArrayList<CharRange>();
        for (var transition : dfa.getTransitions()) {
            if (transition.getRight().getStateNumber() == 0) {
                seek.selfLoopRanges.add(transition.getLeft());
            } else {
                exitRanges.add(transition.getLeft());
            }
        }
        if (seek.selfLoopRanges.isEmpty() || exitRanges.isEmpty()) {
            return null;
        }
        var exitChars = new ArrayList<Character>();
        for (var range : exitRanges) {
            if ((int) range.getEnd() - (int) range.getStart() + 1 > MAX_LAST_INDEX_SEEK_CHARS - exitChars.size()) {
                exitChars = null;
                break;
            }
            for (int c = range.getStart(); c <= range.getEnd(); c++) {
                exitChars.add((char) c);
            }
        }
        seek.exitChars = exitChars;
        return seek;
    }

    private static BackwardsSeek findDominatingEdgeSeek(DFA dfa, int[] distances) {
        var states = dfa.allStates();
        var reachable = reachableStates(dfa, -1, -1);
        int bestSource = -1;
        char bestChar = 0;
        int bestDepth = -1;
        int[] depths = shortestDepths(dfa);
        for (DFA state : states) {
            if (!reachable[state.getStateNumber()]) {
                continue;
            }
            var transitions = state.getTransitions();
            for (int i = 0; i < transitions.size(); i++) {
                var transition = transitions.get(i);
                if (!transition.getLeft().isSingleCharRange()) {
                    continue;
                }
                char c = transition.getLeft().getStart();
                var beforeEdge = reachableStates(dfa, state.getStateNumber(), i);
                if (!beforeEdge[state.getStateNumber()]) {
                    continue;
                }
                boolean reachesTerminalWithoutEdge = false;
                for (int s = 0; s < beforeEdge.length; s++) {
                    if (beforeEdge[s] && (states.get(s).isAccepting() || distances[s] >= 0)) {
                        reachesTerminalWithoutEdge = true;
                        break;
                    }
                }
                if (reachesTerminalWithoutEdge) {
                    continue;
                }
                boolean duplicateCharBeforeEdge = false;
                for (int s = 0; s < states.size() && !duplicateCharBeforeEdge; s++) {
                    if (!beforeEdge[s]) {
                        continue;
                    }
                    var stateTransitions = states.get(s).getTransitions();
                    for (int j = 0; j < stateTransitions.size(); j++) {
                        if (s == state.getStateNumber() && j == i) {
                            continue;
                        }
                        if (stateTransitions.get(j).getLeft().inRange(c)) {
                            duplicateCharBeforeEdge = true;
                            break;
                        }
                    }
                }
                if (duplicateCharBeforeEdge) {
                    continue;
                }
                int depth = depths[state.getStateNumber()];
                if (depth > bestDepth) {
                    bestDepth = depth;
                    bestSource = state.getStateNumber();
                    bestChar = c;
                }
            }
        }
        if (bestSource == -1) {
            return null;
        }
        var seek = new BackwardsSeek();
        seek.edgeSeek = true;
        seek.sourceState = bestSource;
        seek.seekChar = bestChar;
        return seek;
    }

    private static boolean[] reachableStates(DFA dfa, int ignoredSource, int ignoredTransitionIndex) {
        var states = dfa.allStates();
        boolean[] reachable = new boolean[states.size()];
        ArrayDeque<DFA> queue = new ArrayDeque<>();
        reachable[0] = true;
        queue.add(states.get(0));
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            var transitions = state.getTransitions();
            for (int i = 0; i < transitions.size(); i++) {
                if (state.getStateNumber() == ignoredSource && i == ignoredTransitionIndex) {
                    continue;
                }
                DFA target = transitions.get(i).getRight();
                if (!reachable[target.getStateNumber()]) {
                    reachable[target.getStateNumber()] = true;
                    queue.add(target);
                }
            }
        }
        return reachable;
    }

    private static int[] shortestDepths(DFA dfa) {
        var states = dfa.allStates();
        int[] depths = new int[states.size()];
        Arrays.fill(depths, -1);
        ArrayDeque<DFA> queue = new ArrayDeque<>();
        depths[0] = 0;
        queue.add(states.get(0));
        while (!queue.isEmpty()) {
            DFA state = queue.poll();
            for (var transition : state.getTransitions()) {
                int target = transition.getRight().getStateNumber();
                if (depths[target] == -1) {
                    depths[target] = depths[state.getStateNumber()] + 1;
                    queue.add(transition.getRight());
                }
            }
        }
        return depths;
    }

    private Method createIndexMethodReversed(FindMethodSpec spec, DFA forwardDFA) {
        var simpleReverseMethod = generateSingleCharacterReverseScan(spec, forwardDFA);
        if (simpleReverseMethod.isPresent()) {
            return simpleReverseMethod.get();
        }
        // We're overriding the meaning of the length variable, here it refers to the starting point of the backwards
        // match
        var backwardsSeek = backwardsSeek(spec);
        var vars = new MatchingVars(5, 1, 3, 2, 4);
        var varIndex = 6;
        vars.setLastMatchVar(varIndex++);
        vars.setByteClassVar(varIndex++);
        if (backwardsSeek != null && !backwardsSeek.edgeSeek && backwardsSeek.usesLastIndexOf()) {
            vars.setMaxStartVar(varIndex++);
        }
        var method = mkMethod(spec.indexMethod(), List.of("I", "I"), "I", vars);

        method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));
        if (spec.dfa.isAccepting()) {
            method.set(MatchingVars.LAST_MATCH, read(vars.LENGTH));
        } else {
            method.set(MatchingVars.LAST_MATCH, Integer.MAX_VALUE);
        }

        var loopBoundary = gte(read(MatchingVars.INDEX), read(MatchingVars.LENGTH));

        if (spec.dfa.backwardsIndexOffset() != 0) {
            method.set(MatchingVars.INDEX, sub(read(MatchingVars.INDEX), spec.dfa.backwardsIndexOffset()));
            method.set(MatchingVars.STATE, 0);
            if (spec.dfa.isAccepting()) {
                method.set(MatchingVars.LAST_MATCH, plus(read(MatchingVars.INDEX), 1));
            }
        } else if (shouldSeekBackwards(spec)) {
            var suffix = spec.compilationPolicy.getSuffix().get();
            var postSuffixState = spec.dfa.after(StringUtils.reverse(suffix)).orElseThrow(()
                    -> new IllegalStateException("No DFA state available after consuming suffix. This should be impossible"));
            int state = postSuffixState.getStateNumber();
            method.set(MatchingVars.INDEX, sub(read(MatchingVars.INDEX), suffix.length()));
            method.set(MatchingVars.STATE, state);
            if (postSuffixState.isAccepting()) {
                // awkward--because of the way we're updating the index we have to back off by one
                method.set(MatchingVars.LAST_MATCH, plus(read(MatchingVars.INDEX), 1));
            }
        } else {
            method.set(MatchingVars.STATE, 0);
        }
        if (hasBackwardsDistanceConstant) {
            Expression distance = backwardsDistance();
            Expression start = sub(plus(read(MatchingVars.INDEX), 1), distance);
            method.cond(and(noBackwardsMatch(), and(gte(distance, literal(0)), gte(start, read(MatchingVars.LENGTH)))))
                    .withBody(returnValue(start));
        }
        if (backwardsSeek != null) {
            if (backwardsSeek.edgeSeek) {
                method.set(MatchingVars.INDEX, call("lastIndexOf", Builtin.I, read(MatchingVars.STRING),
                        literal((int) backwardsSeek.seekChar), read(MatchingVars.INDEX)));
                if (backwardsSeek.sourceState != 0) {
                    method.set(MatchingVars.STATE, backwardsSeek.sourceState);
                }
            } else if (backwardsSeek.usesLastIndexOf()) {
                method.set(MatchingVars.MAX_START, -1);
                for (char c : backwardsSeek.exitChars) {
                    Expression position = call("lastIndexOf", Builtin.I, read(MatchingVars.STRING),
                            literal((int) c), read(MatchingVars.INDEX));
                    method.set(MatchingVars.MAX_START,
                            max(read(MatchingVars.MAX_START), position));
                }
                method.set(MatchingVars.INDEX, read(MatchingVars.MAX_START));
            } else {
                Expression selfLoop = selfLoopCondition(backwardsSeek.selfLoopRanges);
                method.loop(gte(read(MatchingVars.INDEX), read(MatchingVars.LENGTH)), List.of(
                        set(MatchingVars.CHAR, DFAMethodComponents.readChar()),
                        cond(not(selfLoop)).withBody(escape()),
                        set(MatchingVars.INDEX, sub(read(MatchingVars.INDEX), 1))
                ));
            }
        }
        method.loop(loopBoundary,
                List.of(
                        set(MatchingVars.CHAR, DFAMethodComponents.readChar()),
                        // This check is necessary so that we don't get an array index out of bounds looking up a byteclass
                        // using non-ascii character from the haystack as our index
                        // TODO: this should be ok regardless of whether we're using byteclasses?
                        // TODO: consider an entirely separate version if we're using byteclasses
                        // current implementation seems overcomplicated
                        maxCharacterCheckIsRequired(spec) ? cond(gt(read(MatchingVars.CHAR), literal((int) spec.dfa.maxChar()))).withBody(List.of(
                                returnValue(read(MatchingVars.LAST_MATCH))
                        )) : new NoOpStatement(),
                        spec.compilationPolicy.useByteClassesForAllStates ? setByteClass(spec) : new NoOpStatement(),
                        spec.compilationPolicy.useByteClassesForAllStates ? buildStateLookupFromByteClass(spec) : buildStateSwitch(spec, -1),
                        DFAMethodComponents.returnLastMatchIfDeadState(),
                        hasBackwardsDistanceConstant ? backwardsDistanceReturn() : new NoOpStatement(),
                        spec.dfa.acceptingStates().isEmpty() ? new NoOpStatement() : DFAMethodComponents.setLastMatchIfAccepted(spec),
                        set(MatchingVars.INDEX, sub(read(MatchingVars.INDEX), 1))
                ));

        method.returnValue(read(MatchingVars.LAST_MATCH));

        return method;
    }

    private static Expression selfLoopCondition(List<CharRange> ranges) {
        Expression condition = null;
        for (CharRange range : ranges) {
            Expression rangeCondition = range.isSingleCharRange()
                    ? eq(read(MatchingVars.CHAR), (int) range.getStart())
                    : and(gte(read(MatchingVars.CHAR), (int) range.getStart()),
                            lte(read(MatchingVars.CHAR), (int) range.getEnd()));
            condition = condition == null ? rangeCondition : or(condition, rangeCondition);
        }
        return condition;
    }

    private Expression backwardsDistance() {
        return arrayRead(getStatic(BACKWARDS_DISTANCE, ReferenceType.of(getClassName()), ArrayType.of(Builtin.I)),
                read(MatchingVars.STATE));
    }

    private CodeElement backwardsDistanceReturn() {
        Expression distance = backwardsDistance();
        Expression start = sub(read(MatchingVars.INDEX), distance);
        // Only use a determined distance before any match has been accepted. After an acceptance, the remaining
        // haystack characters need not follow a path to another accepting state, so the distance no longer proves a
        // match starts there.
        return cond(and(noBackwardsMatch(), and(gte(distance, literal(0)), gte(start, read(MatchingVars.LENGTH)))))
                .withBody(returnValue(start));
    }

    private Expression noBackwardsMatch() {
        return eq(read(MatchingVars.LAST_MATCH), literal(Integer.MAX_VALUE));
    }

    private Optional<Method> generateSingleCharacterReverseScan(FindMethodSpec spec, DFA forwardDFA) {
        // It's important that we use the matching DFA here, as the self-transitions for the initial state on the
        // search DFA ruin the check
        return forwardDFA.firstStateCharacters().flatMap(cs -> {
            // This check handles a{0,1}, which we could handle with an extension of this method, but haven't yet.
            if (factorization.getMinLength() == 0) {
                return Optional.empty();
            }
            if (cs.size() != 1) {
                return Optional.empty();
            }
            char c = cs.iterator().next();
            if (forwardDFA.hasNonPrefix(String.valueOf(c))) {
                return Optional.empty();
            }
            var vars = new MatchingVars(5, 1, 3, 2, 4);
            var method = mkMethod(spec.indexMethod(), List.of("I", "I"), "I", vars);
            method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));
            method.loop(gte(read(MatchingVars.INDEX), read(MatchingVars.LENGTH)), List.of(
                    cond(eq(literal((int) c), DFAMethodComponents.readChar()))
                            .withBody(returnValue(read(MatchingVars.INDEX)))
                            .orElse(set(MatchingVars.INDEX, sub(read(MatchingVars.INDEX), 1)))
            ));
            method.returnValue(Integer.MAX_VALUE);
            return Optional.of(method);
        });
    }

    /**
     * Emits the suffix-driven search, used when the shared suffix can occur in a match only as the match's final
     * characters. Occurrences of the suffix are examined left to right; for each, a backwards scan with the reversed
     * search DFA runs from the state after the reversed suffix, consuming the characters before the occurrence down
     * to FROM. The scan records the lowest position at which the state is accepting--the leftmost start of a match
     * ending at this occurrence's end. The first occurrence with any accepting state is the final occurrence of the
     * leftmost match at or after FROM, so the recorded start plus the occurrence's end is the complete match: the
     * match fields are set and true returned, and find() runs no further scans. Returns false when the occurrences
     * are exhausted.
     * <p>
     * A dead state during an occurrence's scan means no match ending at that occurrence starts lower, so the scan
     * stops and the search moves to the next occurrence. Every match contains the literal suffix, so a match is
     * never zero-length.
     */
    private Method createSuffixDrivenIndexMethod(FindMethodSpec spec) {
        var suffix = spec.compilationPolicy.getSuffix().orElseThrow();
        var postSuffixState = spec.dfa.after(StringUtils.reverse(suffix)).orElseThrow(
                () -> new IllegalStateException("No DFA state available after consuming suffix. This should be impossible"));
        int postSuffixStateNumber = postSuffixState.getStateNumber();
        boolean postSuffixAccepting = postSuffixState.isAccepting();

        var vars = new GenericVars("FROM", "TO", MatchingVars.INDEX, MatchingVars.STATE, MatchingVars.CHAR,
                MatchingVars.LAST_MATCH, "OCC", "K");
        vars.addVar(BYTE_CLASS_FIELD);
        vars.addVar(MatchingVars.STRING);
        var method = mkMethod(spec.indexMethod(), List.of("I", "I"), "Z", vars);

        method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));
        // INDEX holds the next suffix occurrence to examine; occurrences before FROM cannot host a match starting
        // at or after FROM, so the search begins at the first occurrence at or after FROM
        method.set(MatchingVars.INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                getStatic(SUFFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)),
                read("FROM")));

        method.loop(gte(read(MatchingVars.INDEX), literal(0)), List.of(
                set("OCC", read(MatchingVars.INDEX)),
                // matches must lie within [FROM, TO); occurrences are examined left to right, so once one ends past
                // TO, every later occurrence does too
                cond(gt(plus(read("OCC"), literal(suffix.length())), read("TO"))).withBody(returnValue(literal(false))),
                set("K", sub(read("OCC"), 1)),
                set(MatchingVars.STATE, postSuffixStateNumber),
                set(MatchingVars.LAST_MATCH, postSuffixAccepting ? read("OCC") : literal(-1)),
                loop(and(gte(read("K"), read("FROM")), neq(-1, read(MatchingVars.STATE))),
                        List.of(
                                set(MatchingVars.CHAR, call("charAt", Builtin.C, read(MatchingVars.STRING), read("K"))),
                                maxCharacterCheckIsRequired(spec) ? cond(gt(read(MatchingVars.CHAR), literal((int) spec.dfa.maxChar())))
                                        .withBody(List.of(set(MatchingVars.STATE, -1), escape())) : new NoOpStatement(),
                                spec.compilationPolicy.useByteClassesForAllStates ? setByteClass(spec) : new NoOpStatement(),
                                spec.compilationPolicy.useByteClassesForAllStates ? buildStateLookupFromByteClass(spec) : buildStateSwitch(spec, -1),
                                cond(eq(-1, read(MatchingVars.STATE))).withBody(escape()),
                                // keep the lowest start seen: the scan moves left, so the last accepting position is
                                // the leftmost. When the state is accepting but terminal, no lower position can be
                                // accepting, so stop scanning.
                                cond(call(spec.wasAcceptedName(), Builtin.BOOL, thisRef(), read(MatchingVars.STATE)))
                                        .withBody(canAdvanceFromAccepting(spec)
                                                ? List.<CodeElement>of(set(MatchingVars.LAST_MATCH, read("K")))
                                                : List.of(set(MatchingVars.LAST_MATCH, read("K")), escape())),
                                set("K", sub(read("K"), 1))
                        )),
                cond(gt(read(MatchingVars.LAST_MATCH), -1)).withBody(List.of(
                        fieldSet(get(START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.LAST_MATCH)),
                        fieldSet(get(END_FIELD, ReferenceType.of(getClassName()), thisRef()),
                                plus(read("OCC"), suffix.length())),
                        returnValue(literal(true)))),
                set(MatchingVars.INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                        getStatic(SUFFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)),
                        plus(read("OCC"), 1)))
        ));
        method.returnValue(literal(false));
        return method;
    }

    private static boolean canAdvanceFromAccepting(FindMethodSpec spec) {
        return spec.dfa.canAdvanceFromAcceptingState();
    }

    /**
     * Emits the suffix-driven search for languages where the suffix can occur as a proper infix of a match, but where
     * searching backwards from the suffix is guaranteed to find the start of the leftmost match.
     *
     * <p>Occurrences of the shared suffix are examined left to right; for each, a backwards scan with
     * the reversed search DFA runs from the state after the reversed suffix, consuming the characters before the
     * occurrence down to FROM, recording the lowest accepting position--the leftmost start of a match ending at this
     * occurrence's end.</p>
     * <p>A dead state during an occurrence's scan means no match ending at that occurrence starts lower, so the scan
     * stops and the search moves to the next occurrence. Every match contains the literal suffix, so a match is
     * never zero-length.</p>
     */
    private Method createRelaxedSuffixDrivenIndexMethod(FindMethodSpec spec) {
        var suffix = spec.compilationPolicy.getSuffix().orElseThrow();
        var postSuffixState = spec.dfa.after(StringUtils.reverse(suffix)).orElseThrow(
                () -> new IllegalStateException("No DFA state available after consuming suffix. This should be impossible"));
        int postSuffixStateNumber = postSuffixState.getStateNumber();
        boolean postSuffixAccepting = postSuffixState.isAccepting();

        var vars = new GenericVars("FROM", "TO", MatchingVars.INDEX, MatchingVars.STATE, MatchingVars.CHAR,
                MatchingVars.LAST_MATCH, "OCC", "K", "END_INDEX");
        vars.addVar(BYTE_CLASS_FIELD);
        vars.addVar(MatchingVars.STRING);
        var method = mkMethod(spec.indexMethod(), List.of("I", "I"), "Z", vars);

        method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));
        // INDEX holds the next suffix occurrence to examine; occurrences before FROM cannot host a match starting
        // at or after FROM, so the search begins at the first occurrence at or after FROM
        method.set(MatchingVars.INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                getStatic(SUFFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)),
                read("FROM")));

        method.loop(gte(read(MatchingVars.INDEX), literal(0)), List.of(
                set("OCC", read(MatchingVars.INDEX)),
                // matches must lie within [FROM, TO); occurrences are examined left to right, so once one ends past
                // TO, every later occurrence does too
                cond(gt(plus(read("OCC"), literal(suffix.length())), read("TO"))).withBody(returnValue(literal(false))),
                set("K", sub(read("OCC"), 1)),
                set(MatchingVars.STATE, postSuffixStateNumber),
                set(MatchingVars.LAST_MATCH, postSuffixAccepting ? read("OCC") : literal(-1)),
                loop(and(gte(read("K"), read("FROM")), neq(-1, read(MatchingVars.STATE))),
                        List.of(
                                set(MatchingVars.CHAR, call("charAt", Builtin.C, read(MatchingVars.STRING), read("K"))),
                                maxCharacterCheckIsRequired(spec) ? cond(gt(read(MatchingVars.CHAR), literal((int) spec.dfa.maxChar())))
                                        .withBody(List.of(set(MatchingVars.STATE, -1), escape())) : new NoOpStatement(),
                                spec.compilationPolicy.useByteClassesForAllStates ? setByteClass(spec) : new NoOpStatement(),
                                spec.compilationPolicy.useByteClassesForAllStates ? buildStateLookupFromByteClass(spec) : buildStateSwitch(spec, -1),
                                cond(eq(-1, read(MatchingVars.STATE))).withBody(escape()),
                                // keep the lowest start seen: the scan moves left, so the last accepting position is
                                // the leftmost. When the state is accepting but terminal, no lower position can be
                                // accepting, so stop scanning.
                                cond(call(spec.wasAcceptedName(), Builtin.BOOL, thisRef(), read(MatchingVars.STATE)))
                                        .withBody(canAdvanceFromAccepting(spec)
                                                ? List.<CodeElement>of(set(MatchingVars.LAST_MATCH, read("K")))
                                                : List.of(set(MatchingVars.LAST_MATCH, read("K")), escape())),
                                set("K", sub(read("K"), 1))
                        )),
                cond(gt(read(MatchingVars.LAST_MATCH), -1)).withBody(List.of(
                        set("END_INDEX", call(dfaSearchFindMethodSpec.indexMethod(), Builtin.I, thisRef(),
                                read(MatchingVars.LAST_MATCH), read("TO"))),
                        cond(neq(-1, read("END_INDEX"))).withBody(List.of(
                                fieldSet(get(START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.LAST_MATCH)),
                                fieldSet(get(END_FIELD, ReferenceType.of(getClassName()), thisRef()), read("END_INDEX")),
                                returnValue(literal(true)))))),
                set(MatchingVars.INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                        getStatic(SUFFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)),
                        plus(read("OCC"), 1)))
        ));
        method.returnValue(literal(false));
        return method;
    }

    private Method createFindMethod() {

        var method = mkMethod("findImpl", List.of(), "Z");
        method.returnValue(call("findImpl", Builtin.BOOL, thisRef(),
                get(NEXT_START_FIELD, Builtin.I, thisRef()),
                get(LENGTH_FIELD, Builtin.I, thisRef())));
        return method;
    }

    private Method createFindMethodInternal() {
        if (suffixSearchFindMethodSpec != null) {
            return createFindMethodDrivenBySuffix();
        }
        if (relaxedSuffixFindMethodSpec != null) {
            return createFindMethodDrivenByRelaxedSuffix();
        }
        var vars = new GenericVars("FROM", "TO", MatchingVars.INDEX, INDEX_BACKWARDS);
        var method = mkMethod("findImpl", List.of("I", "I"), "Z", vars);

        method.cond(eq(get(NEXT_START_FIELD, Builtin.I, thisRef()), -1
        )).withBody(returnValue(literal(false)));
        method.set(MatchingVars.INDEX,
                call(dfaSearchFindMethodSpec.indexMethod(), Builtin.I, thisRef(),
                        read("FROM"), read("TO")));
        if (compilerOptions.debugOptions.trackStates) {
            method.callStatic(ReferenceType.of(DFADebugUtils.class), "debugIndexForwards", Void.VOID, read(MatchingVars.INDEX));
        }

        // A zero-length match at FROM is reported as (FROM, FROM), and the next
        // search resumes at FROM + 1: like the JDK, an empty match doesn't stick.
        // Without the bumped NEXT_START, repeated find() calls would loop forever
        // returning the same empty match (and running the backwards scan with
        // inverted bounds produces nonsense spans like (1, 0)).
        method.cond(and(neq(-1, read(MatchingVars.INDEX)), eq(read(MatchingVars.INDEX), read("FROM"))))
                .withBody(List.of(
                        fieldSet(get(END_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX)),
                        fieldSet(get(START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX)),
                        fieldSet(get(NEXT_START_FIELD, ReferenceType.of(getClassName()), thisRef()), plus(read(MatchingVars.INDEX), 1)),
                        returnValue(literal(true))));

        if (factorization.canOnlyHaveOneLength()) {
            // If the string can only have one length, no need to search backwards, we can just compute the starting point
            method.cond(neq(-1, read(MatchingVars.INDEX))).withBody(
                            List.of(
                                    fieldSet(get(END_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX)),
                                    fieldSet(get(START_FIELD, ReferenceType.of(getClassName()), thisRef()), sub(read(MatchingVars.INDEX), factorization.getMinLength())),
                                    fieldSet(get(NEXT_START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX)),
                                    returnValue(literal(true))))
                    .orElse(List.of(returnValue(literal(false))));
        } else {
            method.cond(neq(-1, read(MatchingVars.INDEX))).
                    withBody(List.of(
                            // TODO: adding local variables here is a workaround for mako breaking when we inline them
                            set(INDEX_BACKWARDS, call(reversedFindMethodSpec.indexMethod(), Builtin.I, thisRef(),
                                    sub(read(MatchingVars.INDEX), 1), get(FORWARD_START_FIELD, Builtin.I, thisRef()))),
                            fieldSet(get(END_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX)),
                            fieldSet(get(START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(INDEX_BACKWARDS)),
                            fieldSet(get(NEXT_START_FIELD, ReferenceType.of(getClassName()), thisRef()), read(MatchingVars.INDEX)),
                            returnValue(literal(true))))
                    .orElse(List.of(
                            returnValue(literal(false))));
        }
        return method;
    }

    /**
     * find() when the suffix-driven search applies: it locates the leftmost match at or after the search start and
     * sets the start and end fields, so no forwards or backwards scans are needed. Every match contains the literal
     * suffix, so matches are never zero-length and the next search resumes at the match's end.
     */
    private Method createFindMethodDrivenBySuffix() {
        var vars = new GenericVars("FROM", "TO");
        var method = mkMethod("findImpl", List.of("I", "I"), "Z", vars);

        method.cond(eq(get(NEXT_START_FIELD, Builtin.I, thisRef()), -1
        )).withBody(returnValue(literal(false)));
        method.cond(call(suffixSearchFindMethodSpec.indexMethod(), Builtin.BOOL, thisRef(), read("FROM"), read("TO")))
                .withBody(List.of(
                        fieldSet(get(NEXT_START_FIELD, ReferenceType.of(getClassName()), thisRef()),
                                get(END_FIELD, Builtin.I, thisRef())),
                        returnValue(literal(true))));
        method.returnValue(literal(false));
        return method;
    }

    /**
     * find() when the relaxed suffix-driven search applies: it locates the leftmost match at or after the search
     * start and sets the start and end fields, so no ordinary forwards and backwards scans run in find() itself.
     * Every match contains the literal suffix, so matches are never zero-length and the next search resumes at the
     * match's end.
     */
    private Method createFindMethodDrivenByRelaxedSuffix() {
        var vars = new GenericVars("FROM", "TO");
        var method = mkMethod("findImpl", List.of("I", "I"), "Z", vars);

        method.cond(eq(get(NEXT_START_FIELD, Builtin.I, thisRef()), -1
        )).withBody(returnValue(literal(false)));
        method.cond(call(relaxedSuffixFindMethodSpec.indexMethod(), Builtin.BOOL, thisRef(), read("FROM"), read("TO")))
                .withBody(List.of(
                        fieldSet(get(NEXT_START_FIELD, ReferenceType.of(getClassName()), thisRef()),
                                get(END_FIELD, Builtin.I, thisRef())),
                        returnValue(literal(true))));
        method.returnValue(literal(false));
        return method;
    }

    private void addStartAndEndMethods() {
        var startMethod = mkMethod("startImpl", List.of(), "I", new GenericVars());
        startMethod.returnValue(get(START_FIELD, Builtin.I, thisRef()));

        var endMethod = mkMethod("endImpl", List.of(), "I", new GenericVars());
        endMethod.returnValue(get(END_FIELD, Builtin.I, thisRef()));
    }

    private void addConstructor() {
        var vars = new GenericVars(MatchingVars.STRING);
        var method = mkMethod("<init>", Arrays.asList(CompilerUtil.STRING_DESCRIPTOR), "V", vars);

        var block = method.addBlock();
        block.readThis();
        block.readVar(vars, MatchingVars.STRING, CompilerUtil.STRING_DESCRIPTOR);
        block.readStatic(CAPTURE_SUPPORT, "Lcom/justinblank/strings/CaptureSupport;");
        block.call("<init>", "com/justinblank/strings/AbstractCapturingMatcher",
                "(Ljava/lang/String;Lcom/justinblank/strings/CaptureSupport;)V", true);
        block.readThis();
        block.readVar(vars, MatchingVars.STRING, CompilerUtil.STRING_DESCRIPTOR);
        block.addOperation(Operation.mkSetField(MatchingVars.STRING, getClassName(), CompilerUtil.STRING_DESCRIPTOR));

        block.readThis();
        block.readVar(vars, MatchingVars.STRING, CompilerUtil.STRING_DESCRIPTOR);
        block.call("length", "java/lang/String", "()I");
        block.addOperation(Operation.mkSetField(MatchingVars.LENGTH, getClassName(), "I"));
        block.addReturn(RETURN);
        addMethod(method);
    }

    private void addFields() {
        addField(new Field(ACC_PRIVATE, STRING_FIELD, CompilerUtil.STRING_DESCRIPTOR, null, null));
        addField(new Field(ACC_PRIVATE, LENGTH_FIELD, "I", null, 0));
        addField(new Field(ACC_PRIVATE, NEXT_START_FIELD, "I", null, 0));
        addField(new Field(ACC_PRIVATE, FORWARD_START_FIELD, "I", null, 0));
        addField(new Field(ACC_PRIVATE, START_FIELD, "I", null, -1));
        addField(new Field(ACC_PRIVATE, END_FIELD, "I", null, -1));
        addField(new Field(ACC_PRIVATE, MATCHED_FIELD, "Z", null, 0));
        if (compilerOptions.debugOptions.trackStates) {
            addConstant("CURRENT_STATE", CompilerUtil.STRING_DESCRIPTOR, "CURRENT_STATE");
            addConstant("INDEX", CompilerUtil.STRING_DESCRIPTOR, "INDEX");
        }
    }

    private void addWasAcceptedMethod(FindMethodSpec spec) {
        var accepting = new ArrayList<>(spec.dfa.acceptingStates());
        accepting.sort(Comparator.comparingInt(DFA::getStateNumber));

        String methodName = spec.wasAcceptedName();
        Method method = mkMethod(methodName, Collections.singletonList("I"), "Z", new GenericVars(MatchingVars.STATE));

        // TODO: we could measure whether the array lookup loses to a state == x || state == y type check
        if (accepting.size() == 1) {
            if (compilerOptions.debugOptions.trackStates) {
                method.addElement(callStatic(DFADebugUtils.class, "debugCallWasAccepted", Void.VOID, read(MatchingVars.STATE)));
            }
            method.returnValue(eq(accepting.get(0).getStateNumber(), read(MatchingVars.STATE)));
        } else {
            String arrayName = spec.wasAcceptedArrayName();
            addArrayOfAcceptingStates(spec, accepting, arrayName);
            method.cond(DFAMethodComponents.isLiveState()).withBody(returnValue(arrayRead(getStatic(arrayName, ReferenceType.of(getClassName()), ArrayType.of(Builtin.BOOL)), read(MatchingVars.STATE))));
            method.returnValue(0);
        }
    }

    private void addArrayOfAcceptingStates(FindMethodSpec spec, List<DFA> accepting, String setName) {
        boolean[] acceptingStates = new boolean[spec.dfa.statesCount()];
        for (var state : accepting) {
            acceptingStates[state.getStateNumber()] = true;
        }
        addArrayConstant(setName, ACC_PRIVATE | ACC_STATIC | ACC_FINAL, acceptingStates);
    }

    // TODO: validate if we can remove this after fixing Unicode limitations
    void addStateMethods() {
        if (!allSpecs().stream().allMatch(spec -> spec.compilationPolicy.useByteClassesForAllStates)) {
            for (var spec : allSpecs()) {
                for (DFA dfaState : spec.dfa.allStates()) {
                    addStateMethod(dfaState, spec);
                }

                var statesCount = spec.statesCount();
                if (statesCount > CompilationPolicy.LARGE_STATE_COUNT) {
                    for (var i = 0; i < statesCount; i += CompilationPolicy.LARGE_STATE_COUNT) {
                        addStateGroupMethod(spec, i, Math.min(i + CompilationPolicy.LARGE_STATE_COUNT, statesCount));
                    }
                }
            }
        }
    }

    private void addStateTransitionStrings() {
        for (var spec : allSpecs()) {
            ByteClasses byteClasses = byteClasses(spec);
            if (byteClasses == null) {
                continue;
            }
            for (var dfaState : spec.dfa.allStates()) {
                stateTransitions.addStateTransitionString(spec, dfaState, byteClasses);
                spec.compilationPolicy.usedByteClasses = true;
            }
        }
    }

    private void addStateGroupMethod(FindMethodSpec spec, int start, int end) {
        String name = stateGroupName(spec, start);
        var method = mkMethod(name, List.of("C", "I"), "I", new GenericVars("C", "I"), ACC_PRIVATE);
        var mainBlock = method.addBlock();
        mainBlock.readThis().readVar(1, "C").readVar(2, "I");
        var switchBlocks = new ArrayList<Block>();
        for (var i = start; i < end; i++) {
            var block = method.addBlock();
            switchBlocks.add(block);
            var descriptor = "(C)I";
            block.call(stateMethodName(spec, i), getClassName(), descriptor);
        }
        var returnBlock = method.addBlock();
        returnBlock.addReturn(IRETURN);

        for (var b : switchBlocks) {
            b.jump(returnBlock, GOTO);
        }

        mainBlock.addOperation(Operation.mkTableSwitch(switchBlocks, switchBlocks.get(0), start, start + switchBlocks.size() - 1));
    }

    static String stateGroupName(FindMethodSpec spec, int start) {
        var name = "stateGroup";
        name += spec.name;
        name += (start / CompilationPolicy.LARGE_STATE_COUNT);
        return name;
    }

    static String stateMethodName(FindMethodSpec spec, int state) {
        return "state" + spec.name + state;
    }

    boolean usesOffsetCalculation(int stateNumber) {
        return forwardOffsets.containsKey(stateNumber) && isUsefulOffset(forwardOffsets.get(stateNumber));
    }

    private void addStateMethod(DFA dfaState, FindMethodSpec spec) {
        String name = stateMethodName(spec, dfaState.getStateNumber());
        List<String> arguments = Arrays.asList("C");
        Vars vars = new GenericVars("c", "byteClass", "stateTransitions", "state");
        var method = mkMethod(name, arguments, "I", vars, ACC_PRIVATE);

        if (compilerOptions.debugOptions.trackStates) {
            method.callStatic(CompilerUtil.internalName(DFADebugUtils.class), "debugState", Void.VOID,
                    literal(dfaState.getStateNumber()), read("c"));
        }
        if (spec.compilationPolicy.useByteClassesForAllStates) {
            Type stateTransitionsType = useShorts(spec) ? ArrayType.of(ArrayType.of(Builtin.S)) : ArrayType.of(ArrayType.of(Builtin.OCTET));
            Type byteClassesType = ArrayType.of(Builtin.OCTET);
            method.cond(gt(read("c"), 127)).withBody(set("byteClass", byteClasses(spec).catchAll)).orElse(
                    set("byteClass", arrayRead(getStatic(byteClassesConstant(spec), ReferenceType.of(getFQCN()), byteClassesType), read("c")))
            );
            method.set("stateTransitions", arrayRead(
                    getStatic(spec.statesConstant(), ReferenceType.of(getClassName()), stateTransitionsType),
                    dfaState.getStateNumber()));
            method.returnValue(arrayRead(read("stateTransitions"), read("byteClass")));
        } else {

            List<Pair<CharRange, Integer>> transitions = dfaState.getTransitions().
                    stream().
                    map(t -> Pair.of(t.getLeft(), t.getRight().getStateNumber())).
                    collect(Collectors.toList());
            if (transitions.size() == 1 && transitions.get(0).getLeft().isSingleCharRange()) {
                var transition = transitions.get(0);
                var charToRecognize = transition.getLeft().getStart();
                method.cond(eq(read("c"), (int) charToRecognize)).withBody(returnValue(transition.getRight()))
                        .orElse(returnValue(-1));
            } else {
                for (var transition : transitions) {
                    var charRange = transition.getLeft();
                    var charToRecognize = transition.getLeft().getStart();
                    if (charRange.isSingleCharRange()) {
                        method.cond(eq(read("c"), (int) charToRecognize)).withBody(returnValue(transition.getRight()));
                    } else {
                        method.cond(and(
                                gte(read("c"), (int) charRange.getStart()),
                                lte(read("c"), (int) charRange.getEnd()))).withBody(returnValue(transition.getRight()));
                    }
                }
                method.returnValue(-1);
            }
        }
    }

    private boolean shouldSeekBackwards(FindMethodSpec spec) {
        // Note that we don't use "useSuffix()" here, the policy may say not to use a suffix because the string is
        // unbounded, or we prefer a prefix, but we can still search backwards with one
        return spec.compilationPolicy.getSuffix().map(StringUtils::isNotEmpty).orElse(false);
    }

    static boolean isUsefulOffset(Offset offset) {
        return offset != null && offset.length > CompilationPolicy.MIN_OFFSET_LENGTH;
    }

    private void addLengthFilterCheck(Method method) {
        var membership = lengthFilter.membership(CompilationPolicy.MAX_LENGTH_FILTER_MODULUS);
        if (membership.isEmpty()) {
            // A single term has the residue check computed from its components; a disjunction has no single residue to
            // check, so it simply gets no filter.
            lengthFilter.single().ifPresent(polynomial -> DFAMethodComponents.checkLengthPolynomial(method, polynomial));
            return;
        }
        var filter = membership.get();
        // checkMinMaxLengthForMatch already rejects lengths below the minimum when it is large enough to be worth
        // checking; only fill the gap (and keep the array index non-negative) for short minimums.
        if (filter.base() > 0 && filter.base() <= CompilationPolicy.THRESHOLD_FOR_CALCULATING_MAX_START) {
            method.cond(lt(read(MatchingVars.LENGTH), filter.base())).withBody(returnValue(0));
        }
        if (!filter.hasResidueInformation()) {
            return;
        }
        addArrayConstant(LENGTH_FILTER, ACC_PRIVATE | ACC_STATIC | ACC_FINAL, filter.minRepresentable());
        Expression remaining = sub(read(MatchingVars.LENGTH), filter.base());
        Expression minRepresentable = arrayRead(
                getStatic(LENGTH_FILTER, ReferenceType.of(getClassName()), ArrayType.of(Builtin.I)),
                mod(remaining, filter.modulus()));
        method.cond(gt(minRepresentable, remaining)).withBody(returnValue(0));
    }

    private Method createMatchesMethod(FindMethodSpec spec) {
        var vars = new MatchingVars(1, 2, 3, 4, 5);
        vars.setByteClassVar(6);
        var method = mkMethod("matchesImpl", new ArrayList<>(), "Z", vars);

        DFAMethodComponents.setLengthLocalVariable(method);
        DFAMethodComponents.checkMinMaxLengthForMatch(method, factorization);
        if (lengthFilter != null) {
            addLengthFilterCheck(method);
        }
        method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));

        int offsetCheckState = 0;
        if (spec.compilationPolicy.usePrefix) {
            var prefix = spec.compilationPolicy.getPrefix().orElseThrow();
            offsetCheckState = spec.dfa.after(prefix).orElseThrow().getStateNumber();

            method.cond(not(call("startsWith", Builtin.BOOL, read(MatchingVars.STRING),
                            getStatic(PREFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)))))
                    .withBody(returnValue(0));
            method.set(MatchingVars.INDEX, prefix.length());
            method.set(MatchingVars.STATE, offsetCheckState);
        } else {
            method.set(MatchingVars.INDEX, 0);
            method.set(MatchingVars.STATE, 0);
        }
        if (usesOffsetCalculation(offsetCheckState)) {
            var offset = forwardOffsets.get(offsetCheckState);
            List<CodeElement> onFailure;
            if (compilerOptions.debugOptions.trackStates) {
                onFailure = List.of(callStatic(DFADebugUtils.class, "failedLookAheadCheck",
                                Void.VOID, read(MatchingVars.INDEX), plus(read(MatchingVars.INDEX), offset.length)),
                        returnValue(false));
            } else {
                onFailure = List.of(returnValue(false));
            }
            for (var element : createOffsetCheck(offset, 0, onFailure)) {
                method.addElement(element);
            }
        }

        var matchesTailLoop = spec.dfa.tailLoop();
        var matchesTailLoopState = matchesTailLoop.map(integer -> spec.dfa.allStates().get(integer));
        var matchesTailLoopMask = matchesTailLoopState.flatMap(DFA::tailLoopCharMask);

        method.loop(DFAMethodComponents.isLiveState(), List.of(
                cond(DFAMethodComponents.atStringEnd())
                        .withBody(List.of(compilerOptions.debugOptions.trackStates ?
                                        callStatic(DFADebugUtils.class, "returnWasAccepted", Void.VOID, read(MatchingVars.STATE)) :
                                        new NoOpStatement(),
                                returnValue(DFAMethodComponents.wasAccepted(spec)))),
                // Tail loop fast-scan: once in the accepting self-loop state, scan remaining characters.
                // If any character is rejected by the self-loop, the match fails. Otherwise it succeeds.
                matchesTailLoopMask.isPresent() ? buildMatchesTailFastScanWithBailOut(
                        matchesTailLoopMask.get(), matchesTailLoop.get()) : new NoOpStatement(),
                set(MatchingVars.CHAR, DFAMethodComponents.readChar()),
                spec.compilationPolicy.useByteClassesForAllStates ? cond(
                        gt(read(MatchingVars.CHAR), (int) spec.dfa.maxChar())).withBody(
                        returnValue(false)) : new NoOpStatement(),
                spec.compilationPolicy.useByteClassesForAllStates ? setByteClass(spec) : new NoOpStatement(),
                spec.compilationPolicy.useByteClassesForAllStates ? buildStateLookupFromByteClass(spec) : buildStateSwitch(spec, -1),
                DFAMethodComponents.incrementIndex()
        ));

        if (compilerOptions.debugOptions.trackStates) {
            method.callStatic(CompilerUtil.internalName(DFADebugUtils.class), "returnWasAccepted", Void.VOID, read(MatchingVars.STATE));
        }
        method.returnValue(DFAMethodComponents.wasAccepted(spec));
        return method;
    }

    private CodeElement buildStateSwitch(FindMethodSpec spec, int onFailure) {
        boolean largeStates = spec.statesCount() > CompilationPolicy.LARGE_STATE_COUNT;
        Switch stateSwitchStatement = null;
        if (largeStates) {
            stateSwitchStatement = new Switch(div(read(MatchingVars.STATE), 64));
        } else {
            stateSwitchStatement = new Switch(read(MatchingVars.STATE));
        }
        if (largeStates) {
            for (var i = 0; i < spec.statesCount(); i += CompilationPolicy.LARGE_STATE_COUNT) {
                stateSwitchStatement.setCase(i / CompilationPolicy.LARGE_STATE_COUNT,
                        set(MatchingVars.STATE,
                                call(stateGroupName(spec, i), Builtin.I, thisRef(), read(MatchingVars.CHAR), read(MatchingVars.STATE))));
            }
        } else {
            for (var i = 0; i < spec.statesCount(); i++) {
                var methodName = stateMethodName(spec, i);
                if (compilerOptions.debugOptions.trackStates) {
                    stateSwitchStatement.setCase(i,
                            List.of(set(MatchingVars.STATE,
                                            call(methodName, Builtin.I, thisRef(), read(MatchingVars.CHAR))),
                                    callStatic(DFADebugUtils.class, "debugStateTransition", Void.VOID,
                                            read(MatchingVars.STATE))));
                } else {
                    stateSwitchStatement.setCase(i,
                            set(MatchingVars.STATE,
                                    call(methodName, Builtin.I, thisRef(), read(MatchingVars.CHAR))));
                }
            }
        }

        stateSwitchStatement.setDefault(List.of(set(MatchingVars.STATE, onFailure)));
        if (spec.compilationPolicy.usedByteClasses) {
            var dfaMaxChar = spec.dfa.maxChar();
            var c = cond(gt(read(MatchingVars.CHAR), (int) dfaMaxChar)).withBody(
                    set(MatchingVars.STATE, onFailure));
            c.orElse(stateSwitchStatement);
            return c;
        }
        return stateSwitchStatement;
    }

    Method createContainedInMethod(FindMethodSpec spec) {
        var vars = new MatchingVars(1, 2, 3, 4, 5);
        int varIndex = 6;
        vars.setByteClassVar(varIndex++);
        if (spec.compilationPolicy.useMaxStart) {
            vars.setMaxStartVar(varIndex++);
        }
        var method = mkMethod("containedInImpl", new ArrayList<>(), "Z", vars);

        DFAMethodComponents.setLengthLocalVariable(method);
        if (spec.compilationPolicy.useMaxStart) {
            method.set(MatchingVars.MAX_START, sub(read(MatchingVars.LENGTH), factorization.getMinLength()));
        }
        method.set(MatchingVars.STRING, get(STRING_FIELD, ReferenceType.of(String.class), thisRef()));

        method.set(MatchingVars.INDEX, 0);
        method.set(MatchingVars.STATE, 0);

        List<CodeElement> outerLoopBody = new ArrayList<>();
        if (spec.compilationPolicy.useMaxStart) {
            method.loop(DFAMethodComponents.inBoundsForStart(), outerLoopBody);
        } else {
            method.loop(DFAMethodComponents.inBounds(), outerLoopBody);
        }

        if (spec.compilationPolicy.usePrefix) {
            var prefix = spec.compilationPolicy.getPrefix().orElseThrow();
            int postPrefixState = spec.dfa.after(prefix).orElseThrow().getStateNumber();

            outerLoopBody.add(set(MatchingVars.INDEX, call("indexOf", Builtin.I, read(MatchingVars.STRING),
                    getStatic(PREFIX_CONSTANT, ReferenceType.of(getClassName()), ReferenceType.of(String.class)),
                    read(MatchingVars.INDEX))));
            outerLoopBody.add(cond(eq(-1, read(MatchingVars.INDEX))).withBody(
                    returnValue(false)));
            outerLoopBody.add(set(MatchingVars.STATE, postPrefixState));

            if (usesOffsetCalculation(postPrefixState)) {
                var offset = forwardOffsets.get(postPrefixState);
                outerLoopBody.addAll(createOffsetCheck(offset, prefix.length(), List.of(
                        DFAMethodComponents.incrementIndex(),
                        set(MatchingVars.STATE, -1))));
            }
            outerLoopBody.add(set(MatchingVars.INDEX, plus(prefix.length(), read(MatchingVars.INDEX))));
        } else {
            outerLoopBody.add(set(MatchingVars.STATE, 0));
        }
        // TODO: sometimes emitting crap invocations of wasAccepted that can be statically known to be false
        // see regex ad*g
        Loop innerLoop = loop(and(
                        lt(read(MatchingVars.INDEX), read(MatchingVars.LENGTH)),
                        neq(-1, read(MatchingVars.STATE))),
                List.of(
                        cond(DFAMethodComponents.wasAccepted(spec))
                                .withBody(returnValue(true)),
                        set(MatchingVars.CHAR, DFAMethodComponents.readChar()),

                        spec.compilationPolicy.useByteClassesForAllStates && spec.dfa.maxChar() < Character.MAX_VALUE ? cond(
                                gt(read(MatchingVars.CHAR), (int) spec.dfa.maxChar())).withBody(
                                List.of(set(MatchingVars.STATE, 0),
                                        DFAMethodComponents.incrementIndex(),
                                        escape())) : new NoOpStatement(),
                        spec.compilationPolicy.useByteClassesForAllStates ? setByteClass(spec) : new NoOpStatement(),
                        spec.compilationPolicy.useByteClassesForAllStates ? buildStateLookupFromByteClass(spec) : buildStateSwitch(spec, -1),
                        DFAMethodComponents.incrementIndex()
                ));
        outerLoopBody.add(innerLoop);
        method.returnValue(DFAMethodComponents.wasAccepted(spec));

        return method;
    }

    private List<CodeElement> createOffsetCheck(Offset offset, int lookahead, List<CodeElement> onFailure) {

        List<CodeElement> elementsToAdd = new ArrayList<>();

        var length = offset.length;
        var targetChar = plus(read(MatchingVars.INDEX), length);
        if (lookahead > 0) {
            targetChar = plus(lookahead, targetChar);
        }
        elementsToAdd.add(set(MatchingVars.CHAR,
                call("charAt", Builtin.C, read(MatchingVars.STRING),
                        targetChar)));
        var charRange = offset.charRange;
        Expression offsetCheck;
        if (charRange.isSingleCharRange()) {
            offsetCheck = neq(read(MatchingVars.CHAR), literal((int) charRange.getStart()));
        } else {
            offsetCheck = or(lt(read(MatchingVars.CHAR), literal((int) charRange.getStart())),
                    gt(read(MatchingVars.CHAR), literal((int) charRange.getEnd())));
        }

        elementsToAdd.add(cond(offsetCheck).withBody(onFailure));
        return elementsToAdd;
    }

    public Collection<Method> allMethods() {
        return new ArrayList<>(super.allMethods());
    }

    private Statement updateIndexBasedOnSuffixIndex() {
        return set(MatchingVars.INDEX, max(sub(read(MatchingVars.SUFFIX_INDEX), factorization.getMaxLength().orElseThrow()), read(MatchingVars.INDEX)));
    }
}
