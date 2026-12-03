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
import java.util.List;

import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import nextflow.lsp.services.SemanticTokensVisitor;
import org.eclipse.lsp4j.SemanticTokensParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static nextflow.lsp.TestUtils.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies semantic tokens in scripts.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class ScriptSemanticTokensTest {

    record Token(int line, int character, int length, String type) {}

    /**
     * Decode the LSP delta-encoded token stream into absolute tokens.
     */
    static List<Token> decode(List<Integer> data) {
        var types = SemanticTokensVisitor.TOKEN_TYPES;
        var result = new ArrayList<Token>();
        int line = 0;
        int ch = 0;
        for( int i = 0; i < data.size(); i += 5 ) {
            int deltaLine = data.get(i);
            int deltaChar = data.get(i + 1);
            if( deltaLine > 0 ) {
                line += deltaLine;
                ch = deltaChar;
            }
            else {
                ch += deltaChar;
            }
            result.add(new Token(line, ch, data.get(i + 2), types.get(data.get(i + 3))));
        }
        return result;
    }

    static List<Token> getTokens(TestServer server, String uri) {
        var st = server.call(s -> s.semanticTokensFull(new SemanticTokensParams(new TextDocumentIdentifier(uri))));
        return st != null ? decode(st.getData()) : null;
    }

    @Test
    void emitFunctionTokenForIncludedName() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            include { HELLO } from './module.nf'

            workflow {
                HELLO()
            }
            """);
        var tokens = getTokens(server, uri);

        // the imported name "HELLO" is highlighted as a function at column 10
        assertThat(tokens).contains(new Token(0, 10, 5, "function"));
        // the token stream is well-formed (groups of 5 ints)
        assertThat(server.call(s -> s.semanticTokensFull(new SemanticTokensParams(new TextDocumentIdentifier(uri)))).getData().size() % 5).isEqualTo(0);
    }

    @Test
    void noNegativeValuesForGStringWithInterpolatedValues() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            workflow {
                def x = 1
                println "${x}${x}"
            }
            """);
        var data = server.call(s -> s.semanticTokensFull(new SemanticTokensParams(new TextDocumentIdentifier(uri)))).getData();

        assertThat(data).allMatch(it -> it >= 0);
    }

    @Test
    void tokenizeNamesByWhatTheyReferTo() {
        var server = TestServer.start();
        var uri = getUri("main.nf");

        server.open("main.nf", """
            process HELLO {
                input:
                val x

                script:
                "echo $x"
            }

            workflow FLOW {
                take:
                input

                main:
                ch = channel.of(input).map { v -> v * 2 }
                HELLO(ch)
                file('a.txt', checkIfExists: true).text

                emit:
                result = ch
            }
            """);
        var tokens = getTokens(server, uri);

        assertThat(tokens).contains(
            // process input and its reference in an interpolated string
            new Token(2, 4, 3, "function"),
            new Token(2, 8, 1, "variable"),
            new Token(5, 5, 5, "string"),
            new Token(5, 11, 1, "variable"),
            // take, variable, namespace, closure param
            new Token(10, 4, 5, "parameter"),
            new Token(13, 4, 2, "variable"),
            new Token(13, 9, 7, "namespace"),
            new Token(13, 20, 5, "variable"),
            new Token(13, 33, 1, "parameter"),
            new Token(13, 38, 1, "variable"),
            // process call, named argument, property
            new Token(14, 4, 5, "function"),
            new Token(15, 18, 13, "parameter"),
            new Token(15, 39, 4, "property"),
            // emit name
            new Token(18, 4, 6, "parameter"),
            new Token(18, 13, 2, "variable")
        );
        // a function with several overloads and an untyped member call are not highlighted
        assertThat(tokens).doesNotContain(new Token(13, 17, 2, "function"), new Token(15, 4, 4, "function"));
    }

    @Test
    void returnNullForFileThatHasNoAst() {
        var server = TestServer.start();

        assertThat(getTokens(server, getUri("not-open.nf"))).isNull();
    }

}
