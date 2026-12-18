/*
 * Copyright 2024-2025, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nextflow.lsp.engine;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static nextflow.lsp.TestUtils.UNUSED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies the nf-lang analysis of the scripts of a batch: which
 * analysis each built script keeps, and how a failing analysis is
 * contained.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class WorkspaceBuildAnalysisTest {

    static TestServer start() {
        return TestServer.start((o) -> o.settle = false);
    }

    static void failAnalysisOf(TestServer server, String fileName) {
        server.workspace().builder().beforeAnalysis = (module) -> {
            if( module.path().endsWith(fileName) )
                throw new IllegalStateException("injected failure");
        };
    }

    @Test
    void containAnalysisFailureToOneScriptOfTheBatch() {
        var server = start();
        failAnalysisOf(server, "bad.nf");
        server.write("bad.nf", "workflow BAD { def x = 1 }\n");
        server.write("good.nf", "workflow { def y = 1 }\n");
        server.settle();
        assertThat(server.messages("bad.nf")).containsExactly(DiagnosticsLedger.INTERNAL_ERROR_MESSAGE);
        assertThat(server.messages("good.nf")).containsExactly(UNUSED);
        assertThat(server.client().getLogMessages()).anyMatch(m -> m.getMessage().contains("Internal error while analysing"));
        assertThat(server.client().getLogMessages()).anyMatch(m -> m.getMessage().startsWith("Failed to analyse a batch of 2 scripts"));
    }

    @Test
    void failTheIncludersOfAScriptWhoseAnalysisFails() {
        var server = start();
        failAnalysisOf(server, "bad.nf");
        server.write("bad.nf", "workflow BAD {}\n");
        server.write("main.nf", "include { BAD } from './bad.nf'\nworkflow { BAD() }\n");
        server.write("good.nf", "workflow { def y = 1 }\n");
        server.settle();
        assertThat(server.messages("bad.nf")).containsExactly(DiagnosticsLedger.INTERNAL_ERROR_MESSAGE);
        assertThat(server.messages("main.nf")).as("not a missing include").containsExactly(DiagnosticsLedger.INTERNAL_ERROR_MESSAGE);
        assertThat(server.messages("good.nf")).containsExactly(UNUSED);
    }

    @Test
    void analyseIncludedScriptsOnceWhenFallingBackToSingleScripts() {
        var server = start();
        var analysesOfLeaf = new int[1];
        server.workspace().builder().beforeAnalysis = (module) -> {
            if( module.path().endsWith("leaf.nf") )
                analysesOfLeaf[0]++;
            if( module.path().endsWith("bad.nf") )
                throw new IllegalStateException("injected failure");
        };
        server.write("leaf.nf", "workflow LEAF { def x = 1 }\n");
        server.write("sub.nf", "include { LEAF } from './leaf.nf'\nworkflow SUB { LEAF() }\n");
        server.write("top.nf", "include { SUB } from './sub.nf'\nworkflow { SUB() }\n");
        server.write("bad.nf", "workflow BAD {}\n");
        server.settle();
        assertThat(server.messages("leaf.nf")).containsExactly(UNUSED);
        assertThat(server.messages("sub.nf")).isEmpty();
        assertThat(server.messages("bad.nf")).containsExactly(DiagnosticsLedger.INTERNAL_ERROR_MESSAGE);
        // the failed batch, then the analysis of top.nf, which covers sub.nf and leaf.nf
        assertThat(analysesOfLeaf[0]).isLessThanOrEqualTo(2);
    }

    @Test
    void retainOneAnalysisAfterEditingSeveralIncludedScripts() {
        var server = start();
        server.open("a.nf", "workflow A {}\n");
        server.open("b.nf", "workflow B {}\n");
        server.write("main.nf", """
            include { A } from './a.nf'
            include { B } from './b.nf'
            workflow { A(); B() }
            """);
        server.settle();

        server.change("a.nf", "workflow A { }\n");
        server.settle();
        server.change("b.nf", "workflow B { }\n");
        server.settle();

        var analyses = server.call(Need.PROJECT, "main.nf", List.<Object>of(), (context) -> {
            var scripts = context.project().scriptView();
            var result = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            for( var uri : scripts.getUris() ) {
                assertThat(scripts.getResolution(uri)).isNotNull();
                result.add(scripts.getAnalysis(uri));
            }
            return List.copyOf(result);
        });
        assertThat(analyses).hasSize(1);
    }

}
