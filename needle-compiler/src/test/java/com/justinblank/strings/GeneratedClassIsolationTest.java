package com.justinblank.strings;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that generated matcher classes can be loaded and run with only the
 * {@code needle-types} classes on the classpath.
 *
 * <p>The guarantee currently applies to classes generated without
 * {@link DebugOptions#trackStates}, whose diagnostic output references
 * compiler-only types. Debug-generated classes are expected to require the
 * compiler on the classpath.</p>
 */
public class GeneratedClassIsolationTest {

    @Test
    void dynamicCaptureClassLoadsWithOnlyNeedleTypes() throws Exception {
        Class<?> generated = loadStandalone("(\\d+)-(\\d+)", "IsolatedDynamicCapture", 0);
        assertStandaloneCaptures(generated, "12-34 56-78", "12-34", "12", "34");
    }

    @Test
    void staticCaptureClassLoadsWithOnlyNeedleTypes() throws Exception {
        Class<?> generated = loadStandalone("(\\d\\d)-(\\d\\d)", "IsolatedStaticCapture", 0);
        assertStandaloneCaptures(generated, "12-34", "12-34", "12", "34");
    }

    @Test
    void leftmostLongestClassLoadsWithOnlyNeedleTypes() throws Exception {
        Class<?> generated = loadStandalone("(a|aa)*", "IsolatedLeftmostLongest", Pattern.LEFTMOST_LONGEST);
        assertStandaloneCaptures(generated, "aaaa", "aaaa", "a");
    }

    private static void assertStandaloneCaptures(Class<?> generated, String input, String group0, String... groups)
            throws Exception {
        ClassLoader isolated = generated.getClassLoader();
        Class<?> capturingMatcher = isolated.loadClass(CapturingMatcher.class.getName());
        assertNotSame(CapturingMatcher.class, capturingMatcher, "generated class must not resolve against the test classpath");
        assertTrue(capturingMatcher.isAssignableFrom(generated), "generated class must implement CapturingMatcher");

        Object matcher = generated.getConstructor(String.class).newInstance(input);
        Method find = generated.getMethod("find");
        assertTrue((Boolean) find.invoke(matcher));
        Method group = generated.getMethod("group", int.class);
        assertEquals(group0, group.invoke(matcher, 0));
        for (int i = 0; i < groups.length; i++) {
            assertEquals(groups[i], group.invoke(matcher, i + 1), "group " + (i + 1));
        }
    }

    /**
     * Compiles {@code regex} and defines the resulting class in a loader whose only library is the local
     * {@code needle-types} classes, so any reference to a compiler class fails to resolve.
     */
    private static Class<?> loadStandalone(String regex, String className, int flags) throws Exception {
        byte[] bytes = DFACompiler.compileToBytes(regex, className, flags);
        URL typesLocation = Matcher.class.getProtectionDomain().getCodeSource().getLocation();
        URLClassLoader typesOnly = new URLClassLoader(new URL[]{typesLocation}, ClassLoader.getPlatformClassLoader());
        return new DefiningLoader(typesOnly).define(className, bytes);
    }

    private static final class DefiningLoader extends ClassLoader {

        DefiningLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
