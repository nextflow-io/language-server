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
package nextflow.lsp.services.script;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonElement;
import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import nextflow.lsp.services.script.dag.PipelineGraph;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static nextflow.lsp.TestUtils.*;
import static nextflow.lsp.util.JsonUtils.asJson;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies the preview of a whole pipeline as a process graph, via the
 * `previewPipeline` command.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class PipelinePreviewTest {

    /** Processes with one input and one output. */
    static final String TOOLS = """
        process FOO {
            input:
            val x

            output:
            val x, emit: x

            script:
            "true"
        }

        process BAR {
            input:
            val x

            output:
            val x, emit: x

            script:
            "true"
        }

        process BAZ {
            input:
            val x

            output:
            val x, emit: x

            script:
            "true"
        }
        """;

    static PipelinePreviewProvider.Response preview(TestServer server, String path, String name) {
        return (PipelinePreviewProvider.Response) executeCommand(server, "nextflow.server.previewPipeline", Arrays.asList(asJson(getUri(path)), asJson(name)));
    }

    /**
     * Preview a workflow in main.nf, with the processes of TOOLS in tools.nf.
     */
    static PipelineGraph previewMain(String name, String contents) {
        var server = TestServer.start();
        server.write("tools.nf", TOOLS);
        server.open("main.nf", contents);
        var response = preview(server, "main.nf", name);
        assertThat(response.error()).isNull();
        return response.result();
    }

    static List<String> edges(PipelineGraph graph) {
        return graph.edges().stream().map(e -> e.source() + " -> " + e.target()).toList();
    }

    static List<String> ids(PipelineGraph graph) {
        return graph.nodes().stream().map(n -> n.id()).toList();
    }

    static PipelineGraph.Node node(PipelineGraph graph, String id) {
        return graph.nodes().stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
    }

    static List<String> conditions(List<PipelineGraph.Condition> conditions) {
        return conditions.stream().map(c -> (c.negated() ? "not " : "") + c.text()).toList();
    }

    /** Format a location as `path:line`, both as shown in an editor. */
    static String at(Location location) {
        return location.getUri().substring(getUri("").length()) + ":" + (location.getRange().getStart().getLine() + 1);
    }

    @Test
    void connectProcessesThroughOperatorsAndVariables() {
        var graph = previewMain(null, """
            include { FOO ; BAR } from './tools.nf'

            workflow {
                FOO(channel.of(1))
                ch = FOO.out.x.map { v -> v + 1 }
                ch_filtered = ch.filter { v -> v > 1 }
                BAR(ch_filtered)
            }
            """);

        assertThat(ids(graph)).containsExactly("FOO", "BAR");
        assertThat(edges(graph)).containsExactly("FOO -> BAR");
    }

    @Test
    void connectProcessesInAPipeline() {
        var graph = previewMain(null, """
            include { FOO ; BAR } from './tools.nf'

            workflow SUB {
                take:
                ch

                main:
                ch | BAR

                emit:
                out = BAR.out
            }

            workflow {
                channel.of(1) | FOO | SUB
            }
            """);

        assertThat(edges(graph)).containsExactly("FOO -> SUB:BAR");
    }

    @Test
    void expandSubworkflowsAcrossScripts() {
        var server = TestServer.start();
        server.write("tools.nf", TOOLS);
        server.write("inner.nf", """
            include { BAR } from './tools.nf'

            workflow INNER {
                take:
                ch

                main:
                BAR(ch)

                emit:
                bar = BAR.out.x
            }
            """);
        server.write("outer.nf", """
            include { INNER as RENAMED } from './inner.nf'

            workflow OUTER {
                take:
                ch

                main:
                RENAMED(ch)

                emit:
                outer = RENAMED.out.bar
            }
            """);
        server.open("main.nf", """
            include { FOO ; BAZ } from './tools.nf'
            include { OUTER } from './outer.nf'

            workflow {
                FOO(1)
                OUTER(FOO.out)
                BAZ(OUTER.out.outer)
            }
            """);

        var graph = preview(server, "main.nf", null).result();

        assertThat(ids(graph)).containsExactly("FOO", "OUTER:RENAMED:BAR", "BAZ");
        assertThat(edges(graph)).containsExactly("FOO -> OUTER:RENAMED:BAR", "OUTER:RENAMED:BAR -> BAZ");
        assertThat(node(graph, "OUTER:RENAMED:BAR").parent()).isEqualTo("OUTER:RENAMED");
        assertThat(node(graph, "FOO").parent()).isNull();
        assertThat(graph.subworkflows()).extracting(s -> s.id()).containsExactly("OUTER", "OUTER:RENAMED");
        assertThat(graph.subworkflows()).extracting(s -> s.parent()).containsExactly(null, "OUTER");
        assertThat(graph.scripts()).extracting(s -> s.uri())
            .containsExactlyInAnyOrder(getUri("main.nf"), getUri("tools.nf"), getUri("outer.nf"), getUri("inner.nf"));
        assertThat(graph.scripts()).noneMatch(s -> s.errors());
    }

    @Test
    void matchArgumentsToTakesAndEmitsToOutputs() {
        var graph = previewMain(null, """
            include { FOO ; BAR ; FOO as SOURCE_A ; FOO as SOURCE_B ; BAZ as SINK_A ; BAZ as SINK_B } from './tools.nf'

            workflow SUB {
                take:
                a
                b

                main:
                FOO(a)
                BAR(b)

                emit:
                foo = FOO.out
                bar = BAR.out
            }

            workflow {
                SOURCE_A(1)
                SOURCE_B(2)
                SUB(SOURCE_A.out, SOURCE_B.out)
                SINK_A(SUB.out.foo)
                SINK_B(SUB.out.bar)
            }
            """);

        assertThat(edges(graph)).containsExactlyInAnyOrder(
            "SOURCE_A -> SUB:FOO",
            "SOURCE_B -> SUB:BAR",
            "SUB:FOO -> SINK_A",
            "SUB:BAR -> SINK_B");
    }

    @Test
    void passThroughASubworkflowWithoutProcesses() {
        var graph = previewMain(null, """
            include { FOO ; BAR } from './tools.nf'

            workflow SUB {
                take:
                ch

                emit:
                ch
            }

            workflow {
                FOO(1)
                SUB(FOO.out)
                BAR(SUB.out)
            }
            """);

        assertThat(edges(graph)).containsExactly("FOO -> BAR");
        assertThat(graph.subworkflows()).extracting(s -> s.id()).containsExactly("SUB");
    }

    @Test
    void numberTheCallsOfASubworkflowCalledInBothBranches() {
        var graph = previewMain(null, """
            include { FOO ; BAR ; BAZ } from './tools.nf'

            params {
                flag: Boolean
            }

            workflow SUB {
                take:
                ch

                main:
                FOO(ch)
                BAR(ch)

                emit:
                foo = FOO.out
                bar = BAR.out
            }

            workflow {
                if( params.flag ) {
                    SUB(1)
                }
                else {
                    SUB(2)
                }
                BAZ(SUB.out.foo)
            }
            """);

        assertThat(graph.subworkflows()).extracting(s -> s.id()).containsExactly("SUB", "SUB#2");
        assertThat(graph.subworkflows()).extracting(s -> s.name()).containsOnly("SUB");
        assertThat(ids(graph)).containsExactly("SUB:FOO", "SUB:BAR", "SUB:FOO#2", "SUB:BAR#2", "BAZ");
        assertThat(node(graph, "SUB:FOO#2").name()).isEqualTo("SUB:FOO");
        assertThat(node(graph, "SUB:FOO#2").parent()).isEqualTo("SUB#2");
        // the edges come from every output of the workflow
        assertThat(edges(graph)).contains("SUB:FOO -> BAZ", "SUB:FOO#2 -> BAZ");
    }

    @Test
    void listTheConditionsOfTheBranchesThatContainACall() {
        var graph = previewMain(null, """
            include { FOO ; BAR ; BAZ } from './tools.nf'

            params {
                a: Boolean
                b: Boolean
            }

            workflow SUB {
                main:
                FOO(1)
            }

            workflow {
                if( (params.a) && (params.b) ) {
                    SUB()
                }
                else if( !params.a ) {
                    BAR(1)
                }
                x = params.b ? 1 : BAZ(1)
            }
            """);

        assertThat(conditions(graph.subworkflows().get(0).conditions())).containsExactly("(params.a) && (params.b)");
        // the condition of the call to SUB is not repeated
        assertThat(conditions(node(graph, "SUB:FOO").conditions())).isEmpty();
        assertThat(conditions(node(graph, "BAR").conditions())).containsExactly("not (params.a) && (params.b)", "!params.a");
        assertThat(node(graph, "BAR").conditions()).extracting(c -> at(c.location())).containsExactly("main.nf:14", "main.nf:17");
        assertThat(conditions(node(graph, "BAZ").conditions())).containsExactly("not params.b");
    }

    @Test
    void showParamsAndPublishedOutputsOfTheEntryWorkflow() {
        var graph = previewMain(null, """
            include { FOO ; BAR } from './tools.nf'

            params {
                input: String
                skip: Boolean
            }

            workflow {
                main:
                FOO(params.input)
                if( !params.skip ) {
                    BAR(FOO.out)
                }
                ch = params.skip ? channel.empty() : FOO.out

                publish:
                results = ch
            }

            output {
                results {
                    path '.'
                }
            }
            """);

        // `skip` only affects conditions
        assertThat(ids(graph)).containsExactly("params.input", "FOO", "BAR", "publish.results");
        assertThat(node(graph, "params.input").kind()).isEqualTo("input");
        assertThat(node(graph, "publish.results").kind()).isEqualTo("output");
        assertThat(edges(graph)).containsExactlyInAnyOrder(
            "params.input -> FOO",
            "FOO -> BAR",
            "FOO -> publish.results");
    }

    @Test
    void showTakesAndEmitsOfANamedWorkflow() {
        var graph = previewMain("SUB", """
            include { FOO } from './tools.nf'

            workflow SUB {
                take:
                ch

                main:
                FOO(ch)

                emit:
                foo = FOO.out
                ch
            }
            """);

        assertThat(ids(graph)).containsExactlyInAnyOrder("take.ch", "SUB:FOO", "emit.foo", "emit.ch");
        assertThat(node(graph, "SUB:FOO").parent()).isNull();
        assertThat(edges(graph)).containsExactlyInAnyOrder("take.ch -> SUB:FOO", "SUB:FOO -> emit.foo", "take.ch -> emit.ch");
    }

    @Test
    void locateDefinitionsAndCalls() {
        var graph = previewMain(null, """
            include { BAR as RENAMED } from './tools.nf'

            workflow SUB {
                main:
                RENAMED(1)
            }

            workflow {
                SUB()
            }
            """);

        var process = node(graph, "SUB:RENAMED");
        assertThat(at(process.definition())).isEqualTo("tools.nf:12");
        assertThat(at(process.call())).isEqualTo("main.nf:5");
        var subworkflow = graph.subworkflows().get(0);
        assertThat(at(subworkflow.definition())).isEqualTo("main.nf:3");
        assertThat(at(subworkflow.call())).isEqualTo("main.nf:9");
    }

    @Test
    void showASubworkflowWithErrorsAsANode() {
        var server = TestServer.start();
        server.write("tools.nf", TOOLS);
        server.write("broken.nf", """
            workflow BROKEN {
                take:
                ch

                main:
                ch2 = undefined_variable

                emit:
                out = ch
            }
            """);
        server.open("main.nf", """
            include { FOO ; BAR } from './tools.nf'
            include { BROKEN } from './broken.nf'

            workflow {
                FOO(1)
                BROKEN(FOO.out)
                BAR(BROKEN.out.out)
            }
            """);

        var graph = preview(server, "main.nf", null).result();

        assertThat(node(graph, "BROKEN").kind()).isEqualTo("workflow");
        assertThat(edges(graph)).containsExactly("FOO -> BROKEN", "BROKEN -> BAR");
        assertThat(graph.subworkflows()).isEmpty();
        assertThat(graph.scripts()).filteredOn(s -> s.errors()).extracting(s -> s.uri()).containsExactly(getUri("broken.nf"));
    }

    @Test
    void showARecursiveCallAsANode() {
        var graph = previewMain("LOOP", """
            include { FOO } from './tools.nf'

            workflow LOOP {
                take:
                ch

                main:
                FOO(ch)
                LOOP(FOO.out)
            }
            """);

        assertThat(node(graph, "LOOP:LOOP").kind()).isEqualTo("workflow");
        assertThat(edges(graph)).containsExactlyInAnyOrder("take.ch -> LOOP:FOO", "LOOP:FOO -> LOOP:LOOP");
    }

    @Test
    void reportAnErrorWhenTheScriptHasErrorsOrTheWorkflowIsUnknown() {
        var server = TestServer.start();
        server.open("main.nf", """
            workflow SUB {
            }
            """);
        assertThat(preview(server, "main.nf", null).error()).isEqualTo("The script has no entry workflow.");
        assertThat(preview(server, "main.nf", "OTHER").error()).isEqualTo("Workflow 'OTHER' was not found.");

        server.open("broken.nf", """
            workflow {
                UNKNOWN()
            }
            """);
        var response = preview(server, "broken.nf", null);
        assertThat(response.result()).isNull();
        assertThat(response.error()).contains("has errors");
    }

    /**
     * The names in the JSON response are the interface with the client.
     */
    @Test
    void serializeTheResponse() {
        var server = TestServer.start();
        server.write("tools.nf", TOOLS);
        server.open("main.nf", """
            include { FOO } from './tools.nf'

            params {
                input: String
            }

            workflow {
                if( params.input ) {
                    FOO(params.input)
                }
            }
            """);

        var gson = new MessageJsonHandler(Map.of()).getGson();
        var json = gson.toJson(preview(server, "main.nf", null)).replace(getUri(""), "");

        assertThat(json).isEqualTo(gson.toJson(gson.fromJson("""
            {
              "result": {
                "nodes": [
                  { "id": "params.input", "kind": "input", "name": "input" },
                  {
                    "id": "FOO",
                    "kind": "process",
                    "name": "FOO",
                    "definition": { "uri": "tools.nf", "range": { "start": { "line": 0, "character": 0 }, "end": { "line": 9, "character": 1 } } },
                    "call": { "uri": "main.nf", "range": { "start": { "line": 8, "character": 8 }, "end": { "line": 8, "character": 25 } } },
                    "conditions": [
                      {
                        "text": "params.input",
                        "negated": false,
                        "location": { "uri": "main.nf", "range": { "start": { "line": 7, "character": 6 }, "end": { "line": 7, "character": 22 } } }
                      }
                    ]
                  }
                ],
                "edges": [ { "source": "params.input", "target": "FOO" } ],
                "subworkflows": [],
                "scripts": [ { "uri": "main.nf", "errors": false }, { "uri": "tools.nf", "errors": false } ]
              }
            }
            """, JsonElement.class)));
    }

}
