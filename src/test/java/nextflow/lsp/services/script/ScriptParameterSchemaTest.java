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

import java.net.URI;

import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import nextflow.lsp.engine.Need;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

/**
 * Specifies the checks of params against the parameter schema
 * (`nextflow_schema.json`) of a pipeline.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class ScriptParameterSchemaTest {

    static final String SCHEMA = """
        {
            "properties": {
                "outdir": { "type": "string" }
            },
            "$defs": {
                "input_options": {
                    "properties": {
                        "input": { "type": "string", "description": "The samplesheet" },
                        "max_cpus": { "type": "integer", "default": 2 }
                    }
                }
            }
        }
        """;

    static TestServer start() {
        return TestServer.start((o) -> o.settle = false);
    }

    @Test
    void reportParamsThatTheSchemaDoesNotDeclare() {
        var server = start();
        server.write("nextflow_schema.json", SCHEMA);
        server.write("main.nf", """
            workflow {
                println(params.input)
                println(params.outdir)
                println(params.max_cpus)
                println(params.inptu)
            }
            """);
        server.settle();
        assertThat(server.messages("main.nf")).containsExactly("Unrecognized parameter `inptu`");
    }

    @Test
    void checkOnlyTheEntryWorkflowOfAScriptWithoutParamsBlock() {
        var server = start();
        server.write("nextflow_schema.json", SCHEMA);
        server.write("main.nf", """
            params {
                other: String
            }

            workflow {
                println(params.other)
            }
            """);
        server.write("mod.nf", """
            workflow FOO {
                println(params.other)
            }
            """);
        server.settle();
        assertThat(server.messages("main.nf")).isEmpty();
        assertThat(server.messages("mod.nf")).isEmpty();
    }

    @Test
    void checkTypesOfParamsInTypedScriptAgainstTheSchema() {
        var server = start();
        server.write("nextflow_schema.json", SCHEMA);
        server.write("main.nf", """
            nextflow.enable.types = true

            workflow {
                def input: String = params.input
                def cpus: String = params.max_cpus
                println(input)
                println(cpus)
            }
            """);
        server.settle();
        assertThat(server.messages("main.nf")).singleElement(as(STRING))
            .contains("with type String cannot be assigned to value with type Integer");
    }

    @Test
    void reportInvalidSchemaOnTheEntryWorkflow() {
        var server = start();
        server.write("nextflow_schema.json", "{ \"properties\": ");
        server.write("main.nf", """
            workflow {
                println(params.input)
            }
            """);
        server.settle();
        assertThat(server.messages("main.nf"))
            .containsExactly("Failed to parse parameter schema -- check nextflow_schema.json for possible errors");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{ properties: { input: { type: 'string' } } }",
        "{ \"properties\": {}, }",
        "{ \"properties\": {} } {}",
        "// comment\n{ \"properties\": {} }",
        "properties"
    })
    void reportSchemaThatIsNotStrictJson(String schema) {
        var server = start();
        server.write("nextflow_schema.json", schema);
        server.write("main.nf", """
            workflow {
                println(params.input)
            }
            """);
        server.settle();
        assertThat(server.messages("main.nf"))
            .containsExactly("Failed to parse parameter schema -- check nextflow_schema.json for possible errors");
    }

    @Test
    void readSchemaOfScriptWithSyntaxErrors() {
        var server = start();
        server.write("nextflow_schema.json", SCHEMA);
        server.open("main.nf", """
            workflow {
                println(params.)
            }
            """);
        server.settle();
        var uri = URI.create(server.uri("main.nf"));
        var schema = server.call(Need.FILE, "main.nf", null, (context) -> context.project().scriptView().getParameterSchema(uri));
        assertThat(schema).isNotNull();
        assertThat(schema.params()).containsOnlyKeys("outdir", "input", "max_cpus");
        assertThat(server.messages("main.nf")).doesNotContain("Unrecognized parameter ``");
    }

    @Test
    void ignoreSchemaThatDeclaresNoParams() {
        var server = start();
        server.write("nextflow_schema.json", "{}\n");
        server.write("main.nf", """
            workflow {
                println(params.input)
            }
            """);
        server.settle();
        assertThat(server.messages("main.nf")).isEmpty();
    }

}
