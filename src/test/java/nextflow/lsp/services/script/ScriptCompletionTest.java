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

import java.util.List;
import java.util.Map;

import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static nextflow.lsp.TestUtils.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies code completion in scripts.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class ScriptCompletionTest {

    static List<CompletionItem> getCompletions(TestServer server, String uri, Position position) {
        return getCompletions(server, uri, position, false);
    }

    static List<CompletionItem> getCompletions(TestServer server, String uri, Position position, boolean extended) {
        server.configure(Map.of("nextflow.completion.extended", extended));
        return server
            .call(s -> s.completion(new CompletionParams(new TextDocumentIdentifier(uri), position)))
            .getLeft();
    }

    static final String MODULE = """
        def sayHello() {
        }

        process HELLO {
            script:
            \"""
            echo hello
            \"""
        }

        workflow HELLO_FLOW {
        }
        """;

    static CompletionItem findByLabel(List<CompletionItem> completions, String label) {
        return completions.stream()
            .filter(it -> label.equals(it.getLabel()))
            .findFirst().orElse(null);
    }

    @Test
    void getCompletionProposalsForPropertyExpression() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                workflow.f
            }
            """);
        var completions = getCompletions(server, uri, new Position(1, 14));

        assertThat(completions).extracting(CompletionItem::getLabel).allMatch(label -> label.startsWith("f"));
        var failOnIgnore = findByLabel(completions, "failOnIgnore");
        assertThat(failOnIgnore.getLabelDetails().getDescription()).isEqualTo("Boolean");
        assertThat(failOnIgnore.getKind()).isEqualTo(CompletionItemKind.Constant);
        assertThat(failOnIgnore.getDetail()).isEqualTo("failOnIgnore: Boolean");
        var fusion = findByLabel(completions, "fusion");
        assertThat(fusion.getLabelDetails().getDescription()).isEqualTo("namespace");
        assertThat(fusion.getKind()).isEqualTo(CompletionItemKind.Module);
        assertThat(fusion.getDetail()).isEqualTo("(namespace) fusion");

        server.change("main.nf", """
            workflow {
                workflow.config
            }
            """);
        completions = getCompletions(server, uri, new Position(1, 19));

        assertThat(completions).extracting(CompletionItem::getLabel).allMatch(label -> label.startsWith("config"));
        var configFiles = findByLabel(completions, "configFiles");
        assertThat(configFiles.getLabelDetails().getDescription()).isEqualTo("List<Path>");
        assertThat(configFiles.getKind()).isEqualTo(CompletionItemKind.Constant);
        assertThat(configFiles.getDetail()).isEqualTo("configFiles: List<Path>");

        server.change("main.nf", """
            workflow {
                log.
            }
            """);
        completions = getCompletions(server, uri, new Position(1, 8));

        // members of log, not top-level names
        assertThat(completions).extracting(CompletionItem::getLabel).doesNotContain("log", "workflow", "params");
        var logCompletions = completions;
        assertThat(List.of("info", "error", "warn")).allSatisfy(name -> {
            var item = findByLabel(logCompletions, name);
            assertThat(item).isNotNull();
            assertThat(item.getLabelDetails().getDetail()).isEqualTo("(message: String)");
            assertThat(item.getKind()).isEqualTo(CompletionItemKind.Function);
            assertThat(item.getDetail()).isEqualTo(name + "(message: String)");
        });
    }

    @Test
    void completeProcessNameInWorkflowBody() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            process ALIGN {
                script:
                \"""
                echo align
                \"""
            }

            workflow {
                ALI
            }
            """);
        var completions = getCompletions(server, uri, new Position(8, 7));

        assertThat(findByLabel(completions, "ALIGN"))
            .extracting(CompletionItem::getKind)
            .isEqualTo(CompletionItemKind.Function);
    }

    @Test
    void completeIncludedMethodsByAlias() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("module.nf", MODULE);
        server.open("main.nf", """
            include { sayHello as greet } from './module.nf'

            workflow {
                gre
            }
            """);
        var completions = getCompletions(server, uri, new Position(3, 7));

        var greet = findByLabel(completions, "greet");
        assertThat(greet).isNotNull();
        assertThat(greet.getKind()).isEqualTo(CompletionItemKind.Function);
        assertThat(greet.getLabelDetails().getDescription()).isEqualTo("./module.nf");
        assertThat(greet.getAdditionalTextEdits()).isNull();

        // non-extended completion does not suggest definitions that are not included
        server.change("main.nf", """
            include { sayHello as greet } from './module.nf'

            workflow {
                HEL
            }
            """);
        completions = getCompletions(server, uri, new Position(3, 7));

        assertThat(completions).extracting(CompletionItem::getLabel).doesNotContain("HELLO", "HELLO_FLOW");
    }

    @Test
    void completeExternalMethodsWithIncludeEdit() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("module.nf", MODULE);
        server.open("main.nf", """
            include { sayHello } from './module.nf'

            workflow {
                HEL
            }
            """);
        var completions = getCompletions(server, uri, new Position(3, 7), true);

        // definitions that are not included add an include after the last one
        assertThat(List.of("HELLO", "HELLO_FLOW")).allSatisfy(name -> {
            var item = findByLabel(completions, name);
            assertThat(item).isNotNull();
            assertThat(item.getKind()).isEqualTo(CompletionItemKind.Function);
            assertThat(item.getLabelDetails().getDescription()).isEqualTo("./module.nf");
            assertThat(item.getAdditionalTextEdits()).singleElement().satisfies(edit -> {
                assertThat(edit.getRange()).isEqualTo(new Range(new Position(1, 0), new Position(1, 0)));
                assertThat(edit.getNewText()).isEqualTo("include { " + name + " } from './module.nf'\n");
            });
        });

        // definitions that are already included don't add an include
        server.change("main.nf", """
            include { sayHello } from './module.nf'

            workflow {
                say
            }
            """);
        var included = getCompletions(server, uri, new Position(3, 7), true);

        assertThat(findByLabel(included, "sayHello"))
            .extracting(CompletionItem::getAdditionalTextEdits)
            .isNull();
    }

    @Test
    void completeOnlyExternalFunctionsInProcessBody() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("module.nf", MODULE);
        // extended completion offers the definitions of other built files
        server.settle();
        server.open("main.nf", """
            process FOO {
                exec:
                s
            }
            """);
        var completions = getCompletions(server, uri, new Position(2, 5), true);

        // with no includes, the include is added at the top of the script
        assertThat(findByLabel(completions, "sayHello").getAdditionalTextEdits())
            .singleElement()
            .satisfies(edit -> {
                assertThat(edit.getRange()).isEqualTo(new Range(new Position(0, 0), new Position(0, 0)));
                assertThat(edit.getNewText()).isEqualTo("include { sayHello } from './module.nf'\n");
            });

        server.change("main.nf", """
            process FOO {
                exec:
                HEL
            }
            """);
        completions = getCompletions(server, uri, new Position(2, 7), true);

        assertThat(completions).extracting(CompletionItem::getLabel).doesNotContain("HELLO", "HELLO_FLOW");
    }

    @Test
    void completeProcessDirectiveInProcessBody() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            process FOO {
                cp
                script:
                \"""
                echo foo
                \"""
            }
            """);
        var completions = getCompletions(server, uri, new Position(1, 6));

        assertThat(findByLabel(completions, "cpus")).isNotNull();
    }

    @Test
    void completeMembersInScriptWithAnotherSyntaxError() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                def foo: Path = file('a.txt')
                foo.
            }

            def broken() {
                return 1 +
            }
            """);
        var completions = getCompletions(server, uri, new Position(2, 8));

        // both errors are reported, so the script is not well-formed
        assertThat(server.client().getDiagnostics(uri)).hasSizeGreaterThanOrEqualTo(2);
        assertThat(completions).extracting(CompletionItem::getLabel).contains("baseName", "name", "text");
        assertThat(completions).extracting(CompletionItem::getLabel).doesNotContain("foo", "workflow");

        server.change("main.nf", """
            workflow {
                def foo: Path = file('a.txt')
                foo.ba
            }

            def broken() {
                return 1 +
            }
            """);
        completions = getCompletions(server, uri, new Position(2, 10));

        assertThat(completions).extracting(CompletionItem::getLabel).contains("baseName");
        assertThat(completions).extracting(CompletionItem::getLabel).allMatch(label -> label.startsWith("ba"));
    }

    @Test
    void completeMembersAfterDotWhenTheNextLineContinuesTheExpression() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        // `channel.` followed by `ch = ...` is parsed as `channel.ch = ...`
        server.open("main.nf", """
            workflow {
                channel.
                ch = 1
            }
            """);
        var completions = getCompletions(server, uri, new Position(1, 12));

        assertThat(completions).extracting(CompletionItem::getLabel).contains("of", "fromPath", "empty");
    }

    @Test
    void completeVariablesOfClosureBodyAfterItsLastStatement() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                channel.of(1).map { v ->
                    def w = v

                }
            }
            """);
        var completions = getCompletions(server, uri, new Position(3, 8));

        assertThat(completions).extracting(CompletionItem::getLabel).contains("v", "w");
    }

    @Test
    void excludeClosureParamsAfterTheClosure() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                channel.of(1).map { v -> v }
            }
            """);
        var completions = getCompletions(server, uri, new Position(1, 32));

        assertThat(completions).extracting(CompletionItem::getLabel).doesNotContain("v");
    }

    @Test
    void noItemForMissingNameOfIncompleteDeclaration() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                def x = 1
                def 
            }
            """);
        var completions = getCompletions(server, uri, new Position(2, 8));

        assertThat(completions).extracting(CompletionItem::getLabel).contains("x").doesNotContain("");
    }

    @Test
    void noCompletionsInsideComment() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                // foo.
            }
            """);
        var completions = getCompletions(server, uri, new Position(1, 10));

        assertThat(completions).isEmpty();

        server.change("main.nf", """
            // foo.
            workflow {
            }
            """);
        completions = getCompletions(server, uri, new Position(0, 7));

        assertThat(completions).isEmpty();
    }

}
