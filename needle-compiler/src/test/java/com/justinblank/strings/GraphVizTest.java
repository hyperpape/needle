package com.justinblank.strings;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class GraphVizTest {

    @Test
    void thatDFAToGraphvizRuns() {
        var dfa = DFA.createDFA("ab[cd][0-9]+");
        var string = GraphViz.toGraphviz(dfa);
        assertNotNull(string);
        assertNotEquals("", string);
    }

    @Test
    void graphWithoutAcceptingStatesIsValid() {
        var dfa = DFA.createDFA("abc");
        var transducer = dfa.buildBackwardsTransducer(dfa, false);
        var string = GraphViz.toGraphviz(transducer, transducer.distancesToAccepting());
        assertFalse(string.contains("; ;"));
    }
}