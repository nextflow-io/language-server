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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import nextflow.lsp.util.Positions;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.RenameParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static nextflow.lsp.TestUtils.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies renaming symbols in scripts.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class ScriptRenameTest {

    static Map<String,List<TextEdit>> rename(TestServer server, String uri, Position position, String newName) {
        var workspaceEdit = server.call(s -> s.rename(new RenameParams(new TextDocumentIdentifier(uri), position, newName)));
        var result = new HashMap<String,List<TextEdit>>();
        workspaceEdit.getChanges().forEach((key, edits) -> {
            var sorted = new ArrayList<>(edits);
            sorted.sort((a, b) -> (
                Positions.COMPARATOR.compare(a.getRange().getStart(), b.getRange().getStart())
            ));
            result.put(key, sorted);
        });
        return result;
    }

    @Test
    void renameWorkflowDefinitionAndInvocation() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            workflow HELLO {
            }

            workflow {
                HELLO()
            }
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(0, 9), "hi");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(0, 9));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(0, 14));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("hi");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(4, 4));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(4, 9));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("hi");
    }

    @Test
    void renameWorkflowInputDeclarationAndReference() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            workflow HELLO {
                take:
                greeting

                main:
                greeting.view()
            }
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(2, 4), "message");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(2, 4));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(2, 12));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("message");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(5, 4));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(5, 12));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("message");
    }

    @Test
    void renameProcessDefinitionAndInvocation() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            process HELLO {
                script:
                'true'
            }

            workflow {
                HELLO()
            }
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(0, 8), "hi");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(0, 8));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(0, 13));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("hi");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(6, 4));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(6, 9));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("hi");
    }

    @Test
    void renameProcessInputDeclarationAndReference() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            process HELLO {
                input:
                val greeting

                script:
                "echo $greeting"
            }
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(2, 8), "message");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(2, 8));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(2, 16));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("message");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(5, 11));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(5, 19));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("message");
    }

    @Test
    void renameLocalVariableDeclarationAndReference() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            def msg = 'hello'
            println msg
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(0, 4), "message");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(0, 4));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(0, 7));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("message");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(1, 8));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(1, 11));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("message");
    }

    @Test
    void renameFunctionDefinitionAndCall() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            def hello() {
            }

            workflow {
                hello()
            }
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(0, 4), "hi");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(0, 4));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(0, 9));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("hi");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(4, 4));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(4, 9));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("hi");
    }

    @Test
    void renameFunctionParameterDeclarationAndReference() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        var contents = """
            def hello(greeting: String) {
                println greeting
            }
            """;
        server.open("main.nf", contents);
        var changes = rename(server, uri, new Position(0, 10), "message");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(0, 10));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(0, 18));
        assertThat(changes.get(uri).get(0).getNewText()).isEqualTo("message");
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(1, 12));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(1, 20));
        assertThat(changes.get(uri).get(1).getNewText()).isEqualTo("message");
    }

    @Test
    void renameEveryOverloadOfFunction() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            def greet(name) {
            }

            def greet(name, greeting) {
            }

            workflow {
                greet('a')
                greet('a', 'hi')
            }
            """);
        var changes = rename(server, uri, new Position(0, 4), "hello");

        assertThat(changes.get(uri)).extracting(e -> e.getRange().getStart()).containsExactly(
            new Position(0, 4), new Position(3, 4), new Position(7, 4), new Position(8, 4));
    }

    @Test
    void renameWorkflowOutputAndPublishTarget() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                main:
                ch = channel.of(1)

                publish:
                result = ch
            }

            output {
                result {
                    path '.'
                }
            }
            """);
        var changes = rename(server, uri, new Position(9, 4), "samples");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(5, 4));
        assertThat(changes.get(uri).get(0).getRange().getEnd()).isEqualTo(new Position(5, 10));
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(9, 4));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(9, 10));
    }

    /**
     * A record field is also named by the arguments of the `record()`
     * calls that create it, which can't be found by name.
     */
    @Test
    void refuseToRenameRecordField() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            nextflow.enable.types = true

            record Sample {
                id: String
            }

            workflow {
                def s: Sample = record(id: 'a')
                println s.id
            }
            """);
        var edit = server.call(s -> s.rename(new RenameParams(new TextDocumentIdentifier(uri), new Position(3, 4), "name")));

        assertThat(edit).isNull();
    }

    @Test
    void renameVariableAfterCharactersOutsideTheBasicPlane() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                def x = 1
                println "\uD83D\uDE00 \u00E9 $x"
            }
            """);
        var changes = rename(server, uri, new Position(2, 19), "y");

        assertThat(changes.get(uri)).hasSize(2);
        assertThat(changes.get(uri).get(0).getRange().getStart()).isEqualTo(new Position(1, 8));
        assertThat(changes.get(uri).get(1).getRange().getStart()).isEqualTo(new Position(2, 19));
        assertThat(changes.get(uri).get(1).getRange().getEnd()).isEqualTo(new Position(2, 20));
    }

}
