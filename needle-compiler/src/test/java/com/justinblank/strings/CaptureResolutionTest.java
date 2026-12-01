package com.justinblank.strings;

import com.justinblank.strings.RegexAST.Node;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Verifies {@code capture-resolution.tsv}, the catalog of studied patterns and
 * the analytic layer that resolves each one. The layer is recomputed from the
 * live pipeline, so a change that moves a pattern between layers must update the
 * table.
 */
class CaptureResolutionTest {

    private static final Set<String> LAYERS = Set.of("direct", "suffix", "machine");

    @Test
    void resolutionTableMatchesPipeline() throws Exception {
        var resource = getClass().getClassLoader().getResource("capture-resolution.tsv");
        List<String> lines = Files.readAllLines(Path.of(resource.toURI()));
        List<String> failures = new ArrayList<>();
        int rows = 0;
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t");
            assertEquals(3, columns.length, "Expected three tab-separated columns: " + line);
            String regex = columns[0];
            int flags = Integer.parseInt(columns[1]);
            rows++;
            assertTrue(LAYERS.contains(columns[2]), "Unknown layer '" + columns[2] + "' for " + regex);
            Node node = RegexParser.parse(regex, flags);
            String actual = ourLayer(node);
            if (!columns[2].equals(actual)) {
                failures.add("rule for '" + regex + "': table=" + columns[2] + ", actual=" + actual);
            }
        }
        assertTrue(rows > 0, "No rows read from capture-resolution.tsv");
        if (!failures.isEmpty()) {
            fail(String.join(System.lineSeparator(), failures));
        }
    }

    private static String ourLayer(Node node) {
        if (DirectCapturePlanBuilder.build(node) != null) {
            return "direct";
        }
        if (SuffixCapturePlanBuilder.build(node) != null) {
            return "suffix";
        }
        return "machine";
    }
}
